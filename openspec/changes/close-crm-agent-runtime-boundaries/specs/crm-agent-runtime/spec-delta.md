# 规范增量：CRM 聊天运行时边界治理（crm-agent-runtime）

> 变更 ID：`close-crm-agent-runtime-boundaries` ｜ 档位：B（产品代码 + 测试，不改冻结契约/依赖/DB迁移）

## ADDED / MODIFIED Requirements

### Requirement: R1 单轮执行共享总预算、原子配额与重复调用纠偏
1. 每次聊天生成在入口建立单一 `TurnExecutionBudget`，包含：
   - 共享总截止时间 `crm.ai.total-timeout-seconds`（默认 `180` 秒）；
   - 单轮模型调用上限 `crm.ai.max-model-calls`（默认 `14`）；
   - 单轮工具调用上限 `crm.ai.max-tool-calls`（默认 `10`）；
   - 连续无进展重复读纠偏次数 `crm.ai.duplicate-read-max-corrections`（默认 `1`）。
2. 首响应超时（`firstTokenTimeoutSeconds`）与流式空闲超时（`idleTimeoutSeconds`）继续生效；同模型连接重试、备用模型切换与 SSE 断线续传 MUST 共享同一 `TurnExecutionBudget`，备用模型在预算触顶时 MUST 同样被拦截。
3. 每次派发工具前（含单个模型响应批量申请多个工具回调时）MUST 原子检查并扣减剩余工具额度，禁止整批越界执行。
4. 读类工具按「工具名 + 规范化参数 JSON」识别连续无进展重复调用：首次连续重复返回 1 次有界纠偏提示；纠偏后仍连续重复 MUST 停止继续派发工具。参数校验异常仍沿用 `max-fix-rounds`（默认 `2`）修参提示语义。
5. 单次工具调用受同一剩余总截止时间约束，并通过 `TurnExecutionDeadlineHolder` 与 `TurnDeadlineStatementInterceptor` 将剩余超时下传至 JDBC `Statement` 及同步模型调用；取消、接管或总截止到期时 MUST 中断底层执行与 JDBC 语句并释放流订阅。
6. 预算触顶后复用现有 SSE 终态与降级语义，若有部分输出或已收集证据则优先基于已有结果收尾，保证每轮仅收尾一次且 `Last-Event-ID` 续传可重放终态。

### Requirement: R2 同生成草稿幂等与补参完整校验
1. 在同一 `generationId` 内，相同逻辑起草动作（`sessionId`、`userId`、`actionType`、规范化参数）重复调用时（包括草稿已创建、正文未输出时发生连接失败并重试）MUST 复用原 `pendingId` 与结果；参数不同或新发起的对话轮次 MUST 正常创建新草稿。
2. 补参（`mergeDraft`）MUST 校验所有者（`userId`）、所属会话（`sessionId`）、动作类型（`actionType`）、状态（`DRAFTING`）与有效期（`expireTime`）；已过期的草稿推进 `EXPIRED` 并拒绝补参。
3. 确认阶段保持既有 `SELECT ... FOR UPDATE` 行锁、当前用户权限复核、业务写入与回执同事务、断线后按 `pendingId` 查回执及终态幂等回读语义。

### Requirement: R3 最终上下文统一预算与基于游标的增量摘要
1. 短问改写 `rewrittenQuery` 仅用于检索，送模 `UserMessage` 始终使用受内容安全保护的本轮原始问题。
2. 在图片上下文、记忆、历史对话与知识/业务双源检索全部装配后执行最终预算分配：
   - 系统约束与本轮原始问题受保护，不得裁剪；
   - 历史消息按完整问答对（`user` + `assistant`）从最旧整轮裁剪；
   - 知识与业务检索片段共享检索预算，超限时按 `relevanceScore` 优先保留最相关证据，并同步重编号 `[1]..[k]` 与 `SourceReference` 列表；
   - 发射 `sources` SSE 事件与落盘前 MUST 校验送模编号、SSE 来源及 `activeStream.sources` 一致性。
3. `AiMemoryOrchestrator` 摘要改为基于消息覆盖位置的增量加工：优先摘要已移出或即将移出近期原文窗口的完整问答轮次，覆盖位置单调推进；通过状态校验与乐观锁处理异步竞态、乱序拒绝、失败回退及无游标旧会话兼容，避免摘要与近期历史窗口重复占用预算。

### Requirement: R4 Token 准入估算、多步累计与原子结算
1. 沿用 `user:<id>` 与 `TokenUsageType.CHAT` 口径；在最终上下文装配后使用最终输入估算 token 加上允许输出额度（`crm.ai.budget-estimated-output-tokens`，默认 `2048`）校验并预留额度。
2. 一轮内多步工具调用、失败重试、取消前已返回块与备用模型的真实 usage MUST 累计入账并在所有终态路径幂等结算，不得漏计。
3. 启用预算（`platform.token-budget.enabled=true`，默认保持 `false`）时，以原子方式核算日、月余量与在途额度；结算与释放支持按 `generationId` 幂等去重与瞬时失败重试，覆盖取消、异常释放、缺失 usage 与超时预留自动回收。

## Owner 授权提案 · 最小持久化方案（不在本分支擅自执行）

现有 `platform_token_usage` 缺幂等键、`platform_token_budget` 缺在途预留表、`ai_conversation_memory` 缺摘要覆盖位置列。当前在 `platform.architecture.single-replica=true` 下由进程内原子账本与单调游标保证单实例并发正确性；如需**跨进程重启/崩溃持久化与多实例一致**，提请 owner 授权如下最小 Flyway 迁移（`V44__agent_runtime_persistence.sql`）：

```sql
ALTER TABLE ai_conversation_memory
    ADD COLUMN summary_covered_message_id BIGINT NOT NULL DEFAULT 0 COMMENT '摘要已覆盖的最大ai_message.id';

ALTER TABLE platform_token_usage
    ADD COLUMN idempotency_key VARCHAR(64) NULL COMMENT '生成结算幂等键(generationId)',
    ADD CONSTRAINT uk_platform_token_usage_idem UNIQUE (idempotency_key);

CREATE TABLE IF NOT EXISTS platform_token_reservation
(
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    reservation_id  VARCHAR(64)  NOT NULL COMMENT '生成预留ID(generationId)',
    scope_type      VARCHAR(30)  NOT NULL COMMENT 'USER/SESSION/KNOWLEDGE_BASE/GLOBAL',
    scope_id        VARCHAR(100) NOT NULL COMMENT 'user:<id>等',
    usage_type      VARCHAR(30)  NOT NULL COMMENT 'CHAT等',
    day_key         DATE         NOT NULL COMMENT '日预算周期键',
    month_key       VARCHAR(7)   NOT NULL COMMENT '月预算周期键(YYYY-MM)',
    reserved_tokens BIGINT       NOT NULL COMMENT '在途预留额度',
    settled_tokens  BIGINT       NOT NULL DEFAULT 0 COMMENT '实际结算额度',
    status          VARCHAR(20)  NOT NULL COMMENT 'RESERVED/SETTLED/RELEASED',
    expire_time     DATETIME     NOT NULL COMMENT '崩溃回收超时时间',
    version         INT          NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    create_time     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_token_reservation_id UNIQUE (reservation_id),
    INDEX idx_token_reservation_scope_status (scope_type, scope_id, status, expire_time)
) COMMENT 'AI Token 在途预留与幂等结算账本';
```

- **影响与风险**：需同步更新 `AiConversationMemoryEntity`、`PlatformTokenUsageEntity`、新增 `PlatformTokenReservationEntity` 与 `FlywayMigrationIT.EXPECTED_VERSIONS`（纳入 `"44"`），并通过 `FlywayMigrationIT` 与 `SchemaDriftAuditIT` 真库校验；回退方式按 `migration-runbook.md` 第 5 节恢复迁移前快照。
