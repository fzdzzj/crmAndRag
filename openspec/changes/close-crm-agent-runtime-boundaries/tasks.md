# 任务清单 · 治理 CRM 聊天单轮执行、草稿幂等、上下文与 Token 预算

<!-- id: close-crm-agent-runtime-boundaries -->

## 任务组 1 · 基线核对与 OpenSpec 建卡

- [x] 从 master `88ca0f40` 建立 `feature/close-crm-agent-runtime-boundaries` 分支并核对现状与 `zph-rag` 限额实践
      补勾依据（2026-12-27）：权威树 `git checkout -b feature/close-crm-agent-runtime-boundaries` 源自 `88ca0f40`；已核对 `AiChatStreamLifecycle`、`AiDraftToolExecutors`、`PendingActionServiceImpl`、`AiChatPromptService`、`AiMemoryOrchestrator`、`TokenBudgetService` 与 `D:\code\zph-rag\zph-rag\apps\server\src\modules\rag\rag.service.ts`。
- [x] 编写 OpenSpec 三件套（`proposal.md`、`tasks.md`、`specs/crm-agent-runtime/spec-delta.md`）并界定需 owner 授权的最小持久化方案
      补勾依据（2026-12-27）：`openspec/changes/close-crm-agent-runtime-boundaries/` 三件套已落盘（`proposal.md`、`tasks.md`、`specs/crm-agent-runtime/spec-delta.md`），冻结契约、依赖与已合入迁移脚本均零改动。

## 任务组 2 · 单轮执行上限与资源收尾

- [x] 在 `AiProperties` 增补单轮预算配置并实现共享 `TurnExecutionBudget` 与 `TurnExecutionDeadlineHolder`
      补勾依据（2026-12-27）：`AiProperties.java`（sha256: `7ee9f00fa0815d92`）、`TurnExecutionBudget.java`（`2e8119af39addf9a`）、`TurnExecutionUsageLedger.java`（`1d6cd299d8c5bb11`）、`TurnExecutionDeadlineHolder.java`（`931f29d043c6fcee`）；定向单测 `TurnExecutionRuntimeBoundariesTest` 绿。
- [x] 在 `ModelProviderImpl` 支持 `internalToolExecutionEnabled=false` 透传，并在 `AiChatStreamLifecycle` 接入有界代理循环与 `AiToolCallCoordinator`
      补勾依据（2026-12-27）：`ModelProviderImpl.java`（`9d2c856fa497449a`）、`ModelCallTimeoutSupport.java`（`698ff7826d06a2a5`）、`AiChatStreamLifecycle.java`（`6a8940cdc8fd6a5a`）、`AiToolCallCoordinator.java`（`ea7e7dd7b5b57bbe`）、`AiChatStreamChunkProcessor.java`（`13c65c237feb3a0e`）、`AiChatStreamContext.java`（`b7db46eccb8d01b5`）。
- [x] 实现批量工具派发前原子配额检查、工具名+规范化参数连续重复读识别与一次有界纠偏，保留 `max-fix-rounds` 语义
      补勾依据（2026-12-27）：`CanonicalJsonSupport.java`（`2e8853f1ad1eb566`）、`AiToolCallCoordinator.java`、`TurnExecutionBudget.java`；`TurnExecutionRuntimeBoundariesTest` 覆盖持续调工具、批量恰好触顶及重复读纠偏停机。
- [x] 实现单次工具调用共享总截止时间、JDBC `StatementHandler` 查询超时下传及中断/取消时底层调用与资源实际收尾
      补勾依据（2026-12-27）：`TurnDeadlineStatementInterceptor.java`（`4738561d098f9a1d`）、`TurnExecutionDeadlineHolder.java`、`AiToolCallCoordinator.java`、`ModelCallTimeoutSupport.java`；`TurnExecutionRuntimeBoundariesTest` 验证慢工具中断清理，真库 IT `AgentRuntimeBoundariesMySqlIT` 验证 MyBatis 作用域查询超时下传。
- [x] 实现触顶后复用现有 SSE 终态/降级语义（有证据收尾、只收尾一次、续传重放、备用模型受同一预算约束）
      补勾依据（2026-12-27）：`AiChatStreamErrorRecovery.java`（`bd56179c876273e8`）、`AiChatStreamFinalizer.java`（`a1901a219345e36f`）、`AiChatBudgetFallbackSupport.java`（`6664a09ffd1ff532`）；`TurnExecutionRuntimeBoundariesTest` 与原有 SSE 生命周期用例全绿。

## 任务组 3 · 草稿幂等与确认校验

- [x] 实现同生成（`generationId`）内逻辑起草动作幂等（覆盖 `submitDraft` 与 `mergeDraft`，连接失败重试复用原 `pendingId`、不同参数或新一轮正常起草）
      补勾依据（2026-12-27）：`AiDraftToolExecutors.java`（`9c8df4f7fc4e6c87`）、`TurnExecutionBudget.java`；`TurnExecutionRuntimeBoundariesTest` 验证同参复用、不同参及新一轮正常起草。
- [x] 补齐 `PendingActionServiceImpl.mergeDraft` 对所有者、会话、动作类型、状态及有效期的完整校验，维持确认阶段行锁、权限复核与回执语义
      补勾依据（2026-12-27）：`PendingActionService.java`（`f8f98c8c72e408b0`）、`PendingActionServiceImpl.java`（`06ee2ca21b819ae8`）、`PendingActionGuards.java`（`0afc9420ef99193e`）；`PendingActionServiceImplTest` 与 `AgentRuntimeBoundariesMySqlIT`（`f82b8404e90b718b`）真库验证。

## 任务组 4 · 最终上下文预算与增量摘要

- [x] 修正 `AiChatPromptService`：原始问题受保护进送模 `UserMessage`，`rewrittenQuery` 仅用于检索
      补勾依据（2026-12-27）：`AiChatPromptService.java`（`413283d9941d0468`）、`AiChatPromptServiceTest.java`（`a8ef1a37223135a0`）、`AiChatServiceImpl.java`（`354b778ebcdcf57a`）。
- [x] 实现装配后统一预算分配器 `FinalContextAssembler`：保护系统约束与本轮原始问题、历史按完整问答对裁剪、知识与业务资料共享预算并按相关度优先保留，同步校验送模/SSE/历史引用一致
      补勾依据（2026-12-27）：`FinalContextAssembler.java`（`804c2404e554904b`）、`RetrievalEvidenceBudgetSupport.java`（`de945f2b1515a505`）、`AiChatKnowledgeRetrievalService.java`（`e5607094127e1a03`）；`FinalContextAndIncrementalSummaryTest.java`（`a3c11b639d89cb9e`）绿。
- [x] 改造 `AiMemoryOrchestrator` 为基于消息覆盖位置的增量摘要：优先摘要移出/即将移出窗口的完整轮次，覆盖位置单调推进，处理异步竞态、失败与旧会话兼容
      补勾依据（2026-12-27）：`AiMemoryOrchestrator.java`（`6bd7cabc7b646303`）、`IncrementalSummarySupport.java`（`62949086be7ea959`）；`AiMemoryOrchestratorTest.java`（`37f174dd889d62b3`）与 `FinalContextAndIncrementalSummaryTest` 验证。

## 任务组 5 · Token 准入与原子结算

- [x] 实现送模前基于最终输入与允许输出的额度估算与原子预留（`user:<id>` + `CHAT`），核对并累加一轮内多步工具、重试、取消与备用模型的真实 usage
      补勾依据（2026-12-27）：`AiChatServiceImpl.java`、`AiChatResumeSupport.java`（`f541a783fc8553c0`）、`AiChatStreamFinalizer.java`、`AiChatBudgetFallbackSupport.java`、`TurnExecutionUsageLedger.java`；`TokenBudgetConcurrencyAndSettlementTest.java`（`7e154f45ef9f0a60`）与 `TurnExecutionRuntimeBoundariesTest` 验证。
- [x] 实现启用预算时的日/月余量及在途额度原子核算，支持可重试结算与释放、超时预留回收、缺失用量与重复结算去重，保持 `enabled=false` 默认开关
      补勾依据（2026-12-27）：`TokenBudgetService.java`（`6e97917635f8a6b2`）、`TokenBudgetReservationLedger.java`（`b4307d0d799b4262`）、`TokenUsageRecorderImpl.java`（`243c9cfb8bd0668b`）；`TokenBudgetConcurrencyAndSettlementTest` 验证并发争抢、重算/重复结算去重、超时回收与 `enabled=false` 默认开关。

## 任务组 6 · 本地替身回归、门禁校验与交接

- [x] 编写本地替身/并发/边界测试，覆盖全部 11 类验收场景并先验证新增失败用例后转绿
      补勾依据（2026-12-27）：新增 `TurnExecutionRuntimeBoundariesTest`（`eaec801278b8e1fb`）、`FinalContextAndIncrementalSummaryTest`（`a3c11b639d89cb9e`）、`TokenBudgetConcurrencyAndSettlementTest`（`7e154f45ef9f0a60`）、`AgentRuntimeBoundariesMySqlIT`（`f82b8404e90b718b`），142 项定向单测与 3 项真库 MySQL IT 全部通过。
- [x] 在权威树运行定向测试、适用 IT（核对 Docker 与 `mysql:8.0.36`）及 `merge-gate.sh` 静态门禁
      补勾依据（2026-12-27）：`docker info`（29.6.2 在线）与 `mysql:8.0.36` 实测就绪；`mvn -o -B -ntp spotless:apply clean verify` exit 0（Surefire 2340/0/0/1，Failsafe 166/0/0/18，Checkstyle 0，PMD 0，SpotBugs 0）；`bash scripts/merge-gate.sh` exit 0（已执行子门禁全绿，10 项报告 PASS，其中 `[baseline]`、`[frontend-unit]` 247/247、`[hook]`、`[bijection]` 12/12、`[pmd-baseline]` 0/0/0 全通过）。
- [x] 更新协作树交接与任务卡，汇总变更范围、证据哈希、门禁输出及需 owner 审批的最小持久化方案
      补勾依据（2026-12-27）：已于协作树生成 `work/task-card-close-crm-agent-runtime-boundaries.md` 与 `work/handoff-close-crm-agent-runtime-boundaries.md`，提交至 `feature/close-crm-agent-runtime-boundaries` 等待 owner 独立复核（未合并、未 push）。
