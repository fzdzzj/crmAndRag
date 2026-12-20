# 任务清单 · 修复聊天 Token 预算账本对齐

<!-- id: fix-chat-token-budget-accounting -->
<!-- verify: bash scripts/merge-gate.sh --with-verify -->

- [x] 1. 对齐账本用户引用并验证聊天预算查询与拒绝事件。
      补勾依据：`mvn -o -B -ntp -Dtest=TokenBudgetServiceTest,AiChatResumeSupportBudgetGateTest test` 在未修复时复现 3 个失败，日志 SHA-256 `f9f3d3ab840045d24fa55a3c274975b8b62817f0f3de2a7504ca8e9c478b36f9`。修复后 16 个定向单测及 8 个 `AiTokenUsageControllerIT` MySQL 用例均通过，日志 SHA-256 `f099e8f3e807eef69045d7409a0118f1fcb4eef776088d6154dc09f2c326f465`。
- [x] 2. 修复预算边界与周期数据，跑日月限额与零预估回归。
      补勾依据：同一修复日志含 `TokenBudgetServiceTest`、`TokenUsageRecorderImplTest` 与 PMD 检查的成功结果。复跑 `mvn -o -B -ntp -Dtest=TokenBudgetServiceTest,AiChatResumeSupportBudgetGateTest,TokenUsageRecorderImplTest test pmd:check`。
- [ ] 3. 运行聚合门禁并记录可复现证据。
- [ ] 4. 完成 B 档复核与合并授权。
