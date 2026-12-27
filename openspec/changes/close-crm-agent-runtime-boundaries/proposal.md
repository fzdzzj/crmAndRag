# 治理 CRM 聊天单轮执行、草稿幂等、上下文与 Token 预算

<!-- id: close-crm-agent-runtime-boundaries -->
<!-- tier: B -->

## 背景与现状核对（基于 master 88ca0f40）

对照 `master 88ca0f40` 源码核对，CRM 助手聊天链路在单轮执行上限、草稿幂等、上下文预算与增量摘要、Token 准入结算四个方向存在以下实际缺口：

1. **单轮执行上限缺失**：
   - `AiChatStreamLifecycle` 通过 `ModelProvider.streamChat` / `ChatClient` 把工具执行交给 Spring AI `OpenAiChatModel` 内部递归循环（`internalToolExecutionEnabled` 默认为 true），既没有单轮模型调用次数上限，也没有单轮工具调用次数上限与共享总截止时间；
   - `AiChatStreamContext.forConnectionRetry()` 与 `forFallback()` 未共享单轮预算对象，`AiProperties` 仅有单次 `llmTimeoutSeconds=60` / `firstTokenTimeoutSeconds` / `idleTimeoutSeconds` 与 `maxFixRounds=2`；
   - 批量 tool_calls 无派发前原子配额检查，无工具名+规范化参数的连续重复读调用检测与有界纠偏，工具执行也未向底层依赖（JDBC/MyBatis、模型同步调用等）下传同一总截止时间；
   - `AiChatStreamChunkProcessor` 仅保留最后一个分片的 `Usage`，多轮工具调用、重试与备用模型的用量未累加。
2. **草稿幂等与补参校验缺口**：
   - `AiDraftToolExecutors` 未携带 `generationId` 与逻辑动作幂等键；同一生成内草稿已落库但正文未输出、连接失败重试或重复提交同参起草时，会重复调用 `submitDraft` 生成多条 `ai_pending_action`，或对已转为 `PENDING` 的 `mergeDraft` 报错；
   - `PendingActionServiceImpl.mergeDraft` 仅校验 `userId` 与 `DRAFTING` 状态，未校验 `sessionId`、未校验 `actionType`、也未校验 `expireTime` 有效期。
3. **最终上下文装配与增量摘要缺口**：
   - `AiChatPromptService.buildMessages` 错误地把 `prepared.rewrittenQuery()` 放入送模 `UserMessage`，未将改写结果仅用于检索而保护用户原始问题；
   - `AiChatPromptService.applyPromptBudget` 在 `AiChatServiceImpl.dispatchChatStream` 注入 `imageContext` 与非槽位 `retrieval.context()` 之前执行，且按单条 `messages.remove(1)` 裁剪，破坏完整问答对；
   - 知识库（`KnowledgeRetrievalServiceImpl`）与业务资料（`BusinessRetrievalService`）各自检索后简单拼接，缺乏共享预算与按相关度优先保留的统一裁剪，且裁剪后未与 SSE `sources` 事件及 `ai_message` 历史引用做同步对齐校验；
   - `AiMemoryOrchestrator.triggerSummary` 始终抓取最近 12 条消息全量重算摘要，既与近期历史窗口重复占用预算，又会在长会话超过窗口后丢失早期约束，且无消息覆盖位置游标。
4. **Token 准入与结算缺口**：
   - `AiChatResumeSupport.rejectIfBudgetExceeded` 在检索与装配前仅传 `estimatedTokens=0L` 检查已落账用量，未用最终送模输入与允许输出估算；
   - `TokenBudgetService` 仅查 `platform_token_usage` 历史求和，启用预算时无日/月在途额度原子预留、无取消/异常/重试/备用模型分步真实 usage 汇总，且 `platform_token_usage` 缺乏幂等键、`platform_token_budget` 缺乏持久预留表。

参考 `D:\code\zph-rag\zph-rag\apps\server\src\modules\rag\rag.service.ts` 中独立限制工具调用（`QA_AGENT_TOOL_RUN_LIMIT = 10`）与模型调用（`QA_AGENT_TOOL_RUN_LIMIT + 3`）的做法，结合本仓 CRM 工具链（查询客户/商机/合同/订单/统计/草稿与备用模型降级）确定默认阈值：
- `crm.ai.total-timeout-seconds = 180`（小于 `sseTimeoutSeconds=300`，覆盖多步工具+重试+收尾）
- `crm.ai.max-tool-calls = 10`（对齐 `zph-rag`，覆盖常规 3~8 步 CRM 复合查询与起草）
- `crm.ai.max-model-calls = 14`（容纳 10 轮工具后的最终综合回答 + 最多 2 次连接重试或 1 次备用模型）
- `crm.ai.duplicate-read-max-corrections = 1`（连续无进展重复读允许 1 次有界纠偏，仍重复停止派发）
- `crm.ai.max-fix-rounds = 2`（保留现有参数错误修复提示语义）
- `crm.ai.budget-estimated-output-tokens = 2048`（对应 `spring.ai.chat.options.max-tokens: 2048` 的单轮允许输出估算基准）

## 变更范围（本分支已授权实现）

1. **单轮执行上限与显式有界代理循环**：
   - 在 `AiProperties` 新增 `totalTimeoutSeconds`、`maxModelCalls`、`maxToolCalls`、`duplicateReadMaxCorrections`、`budgetEstimatedOutputTokens`；
   - 新增 `TurnExecutionBudget` 与 `TurnExecutionDeadlineHolder`，由聊天入口随 `generationId` 创建一次，在同模型重试、备用模型、`AiChatStreamContext` 与 SSE 续传之间共享同一预算与取消句柄；
   - 通过 `ModelCallOptions.extra` 透传 `internalToolExecutionEnabled=false`（不改冻结契约），由 `ModelProviderImpl` 尊重该标志关闭 Spring AI 隐式无界工具环，转由 `AiChatStreamLifecycle` + `AiToolCallCoordinator` 执行显式有界模型/工具循环；
   - 派发工具前逐个原子扣减 `maxToolCalls` 剩余额度（覆盖单响应批量 tool_calls）；按工具名+规范化 JSON 参数识别连续无进展重复读调用，允许 1 次有界纠偏后停止派发；保留 `max-fix-rounds` 参数纠错提示；
   - 工具在受控执行器内按剩余总截止时间限时执行，新增 MyBatis `StatementHandler` 拦截器 `TurnDeadlineStatementInterceptor` 将剩余秒数下传至 `Statement#setQueryTimeout` 并注册取消钩子，配合 `ModelProviderImpl.callWithTimeout` 与 `Future.cancel(true)` 验证底层线程、HTTP/流订阅与 SQL 语句实际收尾；
   - 触顶后复用现有 SSE 终态与降级语义（有部分输出或工具/检索证据时优先收尾或以现有证据产出回答，仅收尾一次，支持 `Last-Event-ID` 续传重放；预算耗尽时禁止备用模型继续外呼）。
2. **草稿幂等与确认**：
   - 在同一生成（`generationId`）内为 `AiDraftToolExecutors` 引入逻辑动作幂等缓存（`generationId + sessionId + userId + actionType + canonicalArgs`，覆盖 `submitDraft` 与 `mergeDraft`），草稿落库但正文未输出、连接失败重试或同参重复提交复用原 `pendingId`，不同参数或新一轮对话正常起草；
   - 在 `PendingActionServiceImpl.mergeDraft` 补齐 `sessionId` 归属、`actionType` 一致性与 `expireTime` 有效期校验（过期自动推进 `EXPIRED` 并拒绝）；
   - 维持确认阶段既有 `FOR UPDATE` 行锁、运行时权限复核、业务写入与回执同事务、断线后按 `pendingId` 查回执及终态幂等回读语义。
3. **最终上下文预算与增量摘要**：
   - `AiChatPromptService.PreparedTurn` 区分 `originalMessage` 与 `rewrittenQuery`，送模 `UserMessage` 始终使用受保护的原始问题，`rewrittenQuery` 仅用于检索；
   - 在 `dispatchChatStream` 集齐系统约束、图片上下文、记忆、历史对话与双源检索结果后，经 `FinalContextAssembler` 统一执行最终预算分配：系统约束与本轮原始问题受保护；历史按完整问答对（user+assistant）从最旧整轮裁剪；知识库与业务资料按共享检索预算与 `relevanceScore` 联合优先保留，同步重编号 `[1]..[k]` 与 `SourceReference` 列表，并在发射 SSE `sources` 与保存 `activeStream.sources` 前校验送模内容、SSE 来源和历史引用的一致性；
   - `AiMemoryOrchestrator` 改造为基于消息覆盖位置的增量摘要：仅摘要已移出或即将移出原文窗口的完整问答轮次，与原有 `summary` 增量合并并单调推进覆盖位置（单副本内存游标 + `AiConversationMemoryEntity.version` 乐观锁），覆盖异步竞态、乱序拒绝、失败回退与无游标旧会话兼容，避免重复占用近期历史预算。
4. **Token 准入与结算**：
   - 沿用 `user:<id>` 与 `TokenUsageType.CHAT` 口径；在最终上下文装配完成后，用 `TokenEstimator.estimate(finalMessages)` + 允许输出额度（`budgetEstimatedOutputTokens`）向 `TokenBudgetService` 执行原子预留；
   - 累加一轮内全部模型调用（工具多轮、失败重试、取消前、备用模型）的真实 usage；在正常完成、接管、错误、取消所有终态路径按 `generationId` 幂等结算并释放多占在途额度，支持结算瞬时失败后的幂等重试；
   - 在启用预算（`platform.token-budget.enabled=true`，默认保持 `false`）时，以作用域锁 + 状态机（`RESERVED -> SETTLED / RELEASED`）原子核算日余量、月余量与在途额度，自动回收超时滞留预留；明确当前无新表/无新列下的进程内并发边界，并整理最小持久化方案（`V44`）供 owner 审批。

## 非目标与需 Owner 授权事项

- **本分支不执行**以下需 owner 授权的动作：数据库结构变更（Flyway 迁移）、新增 Maven/npm 依赖、修改 `com.slz.crm.platform.contract` 冻结契约、真实外发请求（`RAG_BENCHMARK_REAL=1` 等）、以及合并入 `master` 与 `git push`。
- **提交 Owner 审批的最小持久化方案（供跨重启/崩溃恢复与跨进程强一致使用）**：
  1. `platform_token_reservation` 新表（`reservation_id` 唯一键、`scope_type`、`scope_id`、`usage_type`、`day_key`、`month_key`、`reserved_tokens`、`settled_tokens`、`status`、`expire_time`、`version`）；
  2. `platform_token_usage` 新增 `idempotency_key varchar(64) null` 与唯一索引 `uk_token_usage_idempotency`，保证数据库层面对重试结算的去重；
  3. `ai_conversation_memory` 新增 `summary_covered_message_id bigint not null default 0`，使增量摘要覆盖位置跨 JVM 重启持久化。
  - 详见 `specs/crm-agent-runtime/spec-delta.md` 第 5 节与协作树交接文档。

## 风险

- **无新增持久化列时的重启边界**：在 owner 批准 `V44` 迁移前，Token 在途预留、结算幂等表与增量摘要覆盖游标驻留单副本进程内存（符合 `platform.architecture.single-replica: true`），进程重启后在途预留与内存游标不跨重启留存，但数据库已落账 `platform_token_usage` 与 `ai_conversation_memory.summary` 仍完整有效。
- **工具循环接管兼容面**：通过 `ModelCallOptions.extra` 传 `internalToolExecutionEnabled=false` 仅在 CRM 聊天路径开启，既有直接调用 `ModelProvider` 的测试与检索压缩链路行为保持不变。
- **提示词预算默认阈值兼容**：`ai.prompt-max-chars` 默认值保持 `3400` 兼容既有配置，同时在超限时保证受保护段不被裁、双源引用与历史完整问答对按规则收口。

## 验收标准

1. 本地替身回归覆盖：持续调工具触顶、单响应批量工具恰好触顶、零输出重试与换模共享预算、断线续传重放终态、慢工具超时取消及底层资源清理、同生成重试复用原 `pendingId`、不同参数与新一轮正常起草、补参校验与并发确认/终态回读、长输入完整问答裁剪与双源引用一致、增量摘要出窗恢复约束与乱序/失败保护、并发额度争抢原子预留、结算重试去重与取消释放。
2. 权威树（`D:\code\crmAndRag-merge-add-knowledge-admin-api`）运行定向单测、适用 IT（如 `docker info` 在线且条件满足则按 runbook 执行真库验证）、静态门禁（checkstyle / spotbugs / spotless / pmd）及 `merge-gate.sh` 并记录实际命令、结果与未验证边界。
