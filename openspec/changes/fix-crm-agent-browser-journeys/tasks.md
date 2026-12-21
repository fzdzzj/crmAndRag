# 任务清单 · 修复 CRM 浏览器验收链路

<!-- id: fix-crm-agent-browser-journeys -->
<!-- verify: bash scripts/merge-gate.sh --with-verify -->

- [x] 1. `Permission.vue` 统一端点小表与 `allow` 的权限名匹配规则，按实际权限枚举名精确等价并兼容有效历史模块前缀；保持未登记/未授权/错误名/空列表 fail-closed 与 OPEN 放行。
      补勾依据：候选上 `pnpm -C frontend exec vitest run src/components/common/__tests__/Permission.test.ts src/utils/__tests__/permissionNameMatch.test.ts` 可复跑。独立全量前端测试包含这两组共 10 条用例，`logs/merge-gate.log` SHA-256 `7f74e5fae29957cdf8ce948713814e6bb9e67e3170d170ef2b90edb701af0f4a`。
- [x] 2. 补权限匹配回归测试：真实 `getMyPermission` 裸枚举名、历史模块前缀、`extractPermissionNames` 原样行为及其他前缀消费者不回归。
      补勾依据：同上两组测试覆盖历史前缀及 `extractPermissionNames` 原样行为。真实裸权限响应见 CP1 的 `logs/permission-responses.json`，SHA-256 `e88d28786f29d017c072c70979ab800e8481d73349dd9a84e6e7ab310d5b7552`，复跑命令见第 8 项。
- [x] 3. 已转化线索经受查看权限保护的详情展示真实客户/联系人/商机关联，兼容空/部分关联；可选链接只在目标对象自身权限可用时渲染，复用既有列表定位。
      补勾依据：第 8 项命令的 CP2 对照真实转化回执、详情权限及客户跳转。`output/artifacts/cp2-observation.json` SHA-256 `e889000547dafb78b14c7a578faa73120f8a5482073abe47695215e969ca46a4`。授权联系人跳转由 `LeadDetailModal.test.ts` 验证，真实全栈验证缺少目标权限时隐藏联系人链接。
- [x] 4. 补线索关联展示与历史兼容组件/工具回归，覆盖转化、刷新、重开详情可回读同一关联 ID。
      补勾依据：`pnpm -C frontend exec vitest run src/components/sale/__tests__/LeadDetailModal.test.ts` 可复跑，独立全量包含该组 5 条用例，`logs/merge-gate.log` SHA-256 `7f74e5fae29957cdf8ce948713814e6bb9e67e3170d170ef2b90edb701af0f4a`。第 8 项 CP2 实测刷新和重开回读同一组关联。
- [x] 5. `CONTACT_TASK` 共享来源跳转对齐 `#assist-task-<id>`；任务页支持同任务重复点击重新打开，撤权/删除/无效 ID 仍走既有受控路径。
      补勾依据：第 8 项的 CP3、CP5 实测同任务重开、无效 ID、删除、撤权。`output/artifacts/cp3-observation.json` SHA-256 `8a6f4303fc63156bcc868357697545d2902e07e2a874ac8b2df24f40785f9e46`，`cp5-observation.json` SHA-256 `2a14c130f25e3e25526331bda8bc13016a7cabdfc7dbf1c75902a051d95dc2e9`。
- [x] 6. 补共享来源跳转与任务页深链接回归测试。
      补勾依据：`pnpm -C frontend exec vitest run src/utils/__tests__/businessSourceJump.test.ts src/components/ai/__tests__/AiAssistantDrawerBusinessJump.test.ts` 可复跑。独立全量包含该两组共 7 条用例，`logs/merge-gate.log` SHA-256 `7f74e5fae29957cdf8ce948713814e6bb9e67e3170d170ef2b90edb701af0f4a`，页面深链另由第 8 项 CP3 验证。
- [x] 7. 建立独立新验收目录保留原取证；预检测试后端模型外呼隔离（事务后异步 embedding 仅本地或停用）并留外网连接核查证据。
      补勾依据：按最终独立复核报告 §4 启动隔离后端和本地模型替身，运行端到端套件并采样进程连接。`logs/outbound-preflight-review.jsonl` 和 `logs/outbound-during-real-suite-review.jsonl` 共 225 条记录，非回环连接 0 条，SHA-256 分别为 `b999158a2be30f88084d05b3887491aa2fb787f4b45a71478c7eda9a60d04a2a`、`349365510f4b95c3fb85215ace9d9d3169f0fa5854f8670a93c949b981374241`。
- [x] 8. 以候选前端、候选后端、隔离 MySQL 重跑 CP1–CP5（禁用 `getMyPermission` 响应改写），归档日志、观察 JSON、截图、trace 与日志 SHA-256。
      补勾依据：按独立复核报告 §4 启用本地隔离环境，通过执行取证目录的 `input/run-playwright.ps1 -OutputDir <新目录> --grep 'CP[1-5] 真实'` 复跑。独立最终轮 5/5 通过，`logs/final-real-suite.log` SHA-256 `1c5b073800fadb20895e327e40091b30c37d600ae579ad1709130be19c3ab765`，日志、观察、截图与 trace 的清单 SHA-256 `4c85d7ba0358bdfbf2b9b9315ff2adaf6b146926b33beb572203810e38036b54`。此前 CP5 验收脚本与过期调度的竞态保留在复核报告 §6。
- [x] 9. 运行从修复提交重新产生的 `bash scripts/merge-gate.sh --with-verify`、`pnpm -C frontend precommit:check`、OpenAPI 一致性与双树机械核对。
      补勾依据：`bash scripts/merge-gate.sh --with-verify`、`pnpm -C frontend precommit:check`、`bash scripts/check-openapi-consistency.sh`、`bash scripts/tests/review-mechanical-check.sh --branch feature/fix-crm-agent-browser-journeys --master-tree ../crmAndRag --tasks openspec/changes/fix-crm-agent-browser-journeys/tasks.md` 均退出 0。聚合日志 SHA-256 `7f74e5fae29957cdf8ce948713814e6bb9e67e3170d170ef2b90edb701af0f4a`，其余日志及哈希见独立复核报告 §3。
- [x] 10. 写执行交接 `work/handoff-fix-crm-agent-browser-journeys.md`，核对增量范围 `9a384cd4..修复提交` 与双树状态。
      补勾依据：协作树 `work/handoff-fix-crm-agent-browser-journeys.md` SHA-256 `f707eb6b4f584433cb0ef0a99d79381febb3f0c79dede4775de704037cba0ea9`。`git diff --shortstat 9a384cd4 3b51ff8e` 核对为 22 文件、+1266/−50，双树机械核对日志 SHA-256 `97c8803f411b3eef9b864f69e5b88975f1fb7c2a93b5d15bfbed5bbe549cd929`。

## 独立复核记录

A 档独立复核对 `9a384cd4..3b51ff8e` 裁决 GO。报告为协作树 `work/handoff-fix-crm-agent-browser-journeys-final-review.md`，SHA-256 `e6c4afadef12991ee71ede07e749895b8b108f1262164289e6545ac8c50fde61`。本卡所引独立复核日志和浏览器产物位于协作树 `work/evidence-final-review-fix-crm-agent-browser-journeys/`，命令与环境见报告 §3–§5。
