# 任务清单 · 商机跟进任务确认回执

<!-- id: verify-opportunity-assistant-action-receipts -->
<!-- verify: bash scripts/merge-gate.sh --with-verify -->

- [x] 1. 从同一业务插入流程取得任务 ID 并保存确认回执。
      补勾依据：`mvn -o -B -ntp -Dit.test=ContactTaskActionReceiptIT failsafe:integration-test failsafe:verify` 验证单条落库、回滚、过期及旧回执，4 条通过。`target/action-receipt-mysql-recheck.log` SHA-256 `a0c0ddaa32276b7eceef1f1460084e1f1126a582c6b002008c184f9921858fe7`。
- [x] 2. 校验取消、过期、重复确认、不可读与断线后的真实状态。
      补勾依据：上述真库结果覆盖任务删除及权限变化。`pnpm -C frontend exec vitest run src/hooks/__tests__/useAiAction.test.ts` 可复跑，2 条通过。`target/action-receipt-vitest.log` SHA-256 `4bbf1554b94f17e51e053a01ee47da1dc8f0fe290584b5469e8f9a569c41ca1c`。OpenAPI 三例复校通过，`target/action-receipt-openapi-recheck.log` SHA-256 `1427143e7e1eb9c0746aff710597572cad7a7a68aa4aaa6bd0558f93e11ed32f`。
- [x] 3. 验证 OpenAPI、前端与聚合门禁，提交 A 档独立复核。
      补勾依据：候选 `9a384cd4` 上 `bash scripts/check-openapi-consistency.sh`、`pnpm -C frontend precommit:check`、`bash scripts/merge-gate.sh --with-verify` 独立复跑均退出 0。协作树 `work/tmp/enterprise-crm-agent-a-review/` 下 `rerun-openapi.log`、`rerun-precommit.log`、`rerun-full-gate-clean.log` 的 SHA-256 依次为 `d2d0fb500eebc85411105f3b2366f5809b80c0ee6ab25cfa73d9500591758c60`、`7b4362672ed9ead953e6963377136036969e8d6fdeef8c2bb695f7bd8ead14dc`、`4dba1c267c161904d8d2e6e9aae069d956c9afb6d0cd48ec8eb2c805f81ac5e1`。A 档 GO 见 `work/handoff-enterprise-crm-agent-a-review.md` §4.3，报告 SHA-256 `bde174d7cb7f03652b643ae5f6f4edd80be8cf12fd84d8597aaf12966f6927fa`。
