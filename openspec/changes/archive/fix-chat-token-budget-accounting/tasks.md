# 任务清单 · 修复聊天 Token 预算账本对齐

<!-- id: fix-chat-token-budget-accounting -->
<!-- verify: bash scripts/merge-gate.sh --with-verify -->

- [x] 1. 对齐账本用户引用并验证聊天预算查询与拒绝事件。
      补勾依据：`mvn -o -B -ntp -Dtest=TokenBudgetServiceTest,AiChatResumeSupportBudgetGateTest test` 在未修复时复现 3 个失败，日志 SHA-256 `f9f3d3ab840045d24fa55a3c274975b8b62817f0f3de2a7504ca8e9c478b36f9`。修复后 16 个定向单测及 8 个 `AiTokenUsageControllerIT` MySQL 用例均通过，日志 SHA-256 `f099e8f3e807eef69045d7409a0118f1fcb4eef776088d6154dc09f2c326f465`。
- [x] 2. 修复预算边界与周期数据，跑日月限额与零预估回归。
      补勾依据：同一修复日志含 `TokenBudgetServiceTest`、`TokenUsageRecorderImplTest` 与 PMD 检查的成功结果。复跑 `mvn -o -B -ntp -Dtest=TokenBudgetServiceTest,AiChatResumeSupportBudgetGateTest,TokenUsageRecorderImplTest test pmd:check`。
- [x] 3. 运行聚合门禁并记录可复现证据。
      补勾依据：在聚合候选 `9a384cd4` 运行 `bash scripts/merge-gate.sh --with-verify`，退出码 0，11 个子门禁通过。权威树 `target/crm-agent-candidate-full-gate.log` SHA-256 `d63c32b805dbdcc2c28700f97b6378004b1b241b452708fe8da6fb1c80d9886d`。
- [x] 4. 完成 B 档复核与合并授权。
      补勾依据：协作树 `work/handoff-fix-chat-token-budget-accounting-b-review.md` 裁决 GO，报告 SHA-256 `c1cec182bd5692141339e56a968761f97a135530496af44a8578644956b4f0e8`。在 `9a384cd4` 独立执行 `mvn -o -B -ntp -Dtest=TokenBudgetServiceTest,AiChatResumeSupportBudgetGateTest,TokenUsageRecorderImplTest test`，16 条通过，权威树 `target/review-budget-targeted.log` SHA-256 `f1493b20f030fc23edd16d7ce867040e45284d94fa5bf42b77a90dc22e2c8f76`。Owner 回复「ok」授权本地合入。运行 `git show -s --format=%P 95027138` 可核对合入节点 `95027138b21c25851be811bb9d37ffeaa7641669` 的双亲 `cbe634a456da5b5ed089498a62fbd6afdb1a5b82` 和 `c9548215879355717085c66102fe0f352cfc1ecc`。
