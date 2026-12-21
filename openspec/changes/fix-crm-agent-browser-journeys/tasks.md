# 任务清单 · 修复 CRM 浏览器验收链路

<!-- id: fix-crm-agent-browser-journeys -->
<!-- verify: bash scripts/merge-gate.sh --with-verify -->

- [ ] 1. `Permission.vue` 统一端点小表与 `allow` 的权限名匹配规则，按实际权限枚举名精确等价并兼容有效历史模块前缀；保持未登记/未授权/错误名/空列表 fail-closed 与 OPEN 放行。
- [ ] 2. 补权限匹配回归测试：真实 `getMyPermission` 裸枚举名、历史模块前缀、`extractPermissionNames` 原样行为及其他前缀消费者不回归。
- [ ] 3. 已转化线索经受查看权限保护的详情展示真实客户/联系人/商机关联，兼容空/部分关联；可选链接只在目标对象自身权限可用时渲染，复用既有列表定位。
- [ ] 4. 补线索关联展示与历史兼容组件/工具回归，覆盖转化、刷新、重开详情可回读同一关联 ID。
- [ ] 5. `CONTACT_TASK` 共享来源跳转对齐 `#assist-task-<id>`；任务页支持同任务重复点击重新打开，撤权/删除/无效 ID 仍走既有受控路径。
- [ ] 6. 补共享来源跳转与任务页深链接回归测试。
- [ ] 7. 建立独立新验收目录保留原取证；预检测试后端模型外呼隔离（事务后异步 embedding 仅本地或停用）并留外网连接核查证据。
- [ ] 8. 以候选前端、候选后端、隔离 MySQL 重跑 CP1–CP5（禁用 `getMyPermission` 响应改写），归档日志、观察 JSON、截图、trace 与日志 SHA-256。
- [ ] 9. 运行从修复提交重新产生的 `bash scripts/merge-gate.sh --with-verify`、`pnpm -C frontend precommit:check`、OpenAPI 一致性与双树机械核对。
- [ ] 10. 写执行交接 `work/handoff-fix-crm-agent-browser-journeys.md`，核对增量范围 `9a384cd4..修复提交` 与双树状态。
