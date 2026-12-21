# 修复 CRM 浏览器验收链路（权限名等价、转化关联、任务回执深链接）

<!-- id: fix-crm-agent-browser-journeys -->
<!-- tier: A -->
<!-- status: in-progress -->

## 背景

原聚合候选 `9a384cd4a3fa6b2d09817565bc8186cbf2287a85` 的真实浏览器验收暴露三处用户可见缺陷：

1. `frontend/src/components/common/Permission.vue` 直接将运行期端点小表 / `allow` 的 `模块:枚举名` 与 `getMyPermission` 返回的权限名做原样 `includes` 比较；真实后端返回裸枚举名（如 `CUSTOMER_ADD_COMPANY`、`CUSTOMER_UPDATE_CUSTOMER_COMPANY`），导致授权账号看不到编辑、一键转化等受 `Permission` 包裹的入口。
2. 已转化线索没有从受 `GET /sales/lead/{id}`（`CUSTOMER_VIEW_COMPANY`，117）保护的查看入口展示真实客户、联系人关联；查看按钮只弹 toast。
3. AI 助手回执引用 `CONTACT_TASK` 跳到 `/contact/task?id=<id>`，任务页只识别既有 `#assist-task-<id>` 深链接，无法打开真实任务详情；相同任务再次点击也不会重新打开。

## 定档依据（A 档）

按 `docs/review-intensity-policy.md` §二，本卡触及**权限相关语义**（前端按钮门控的权限名匹配规则），保守取 **A 档**（全量门禁 + 证据留痕，复核全量）。定档并不表示后端权限规则或权限枚举发生变化。

### 权限名匹配的等价性证据

- 后端 `PermissionOperates` 枚举（如 `CUSTOMER_ADD_COMPANY(111)`、`CUSTOMER_UPDATE_CUSTOMER_COMPANY(113)`、`CUSTOMER_QUERY_COMPANY(116)`、`CUSTOMER_VIEW_COMPANY(117)`、`TASK_VIEW_TASK(404)`）是权限 ID 与权限语义的单一事实源；`PermissionsInterceptor` 仍按 `@RequirePermission` 枚举与角色权限 ID 判定，行级数据范围仍由现有服务执行，本卡**不修改任何后端权限注解、枚举、角色授权、SQL 或行级权限**。
- 原候选真实后端 `GET /permission/getMyPermission` 对合成角色 9501（已赋 111/113/116/117）返回的是裸枚举名 `CUSTOMER_ADD_COMPANY`、`CUSTOMER_UPDATE_CUSTOMER_COMPANY` 等；原 CP1/CP2 观察 JSON 保留了原始响应。
- 前端运行期端点小表与历史模拟数据只把同一枚举写成 `customer:CUSTOMER_UPDATE_CUSTOMER_COMPANY` 等历史模块前缀形式；两者枚举段完全一致。原 `Permission.vue` 未做等价归一，属于既有接线缺陷（`git diff cbe634a4..9a384cd4` 未改 `Permission.vue`、`uiEndpointPermissions.ts`、`endpointPermission.ts`、`types/permission.ts`）。
- 修复只在前端 `Permission.vue` 的消费侧引入统一匹配函数：取有效历史模块前缀（`customer`/`sales`/`finance`/`task`/`report`/`system`/`project`/`privacy`/`ai`/`knowledge`）之后的**实际权限枚举名**做精确全等比较；裸枚举名保持原样；`extractPermissionNames` 行为不变，侧栏等仍读 `模块:` 前缀的消费者不受影响。未登记端点 fail-closed、未授权、错误权限名、空列表均不渲染，OPEN（`null`）端点原有放行语义不变。因此确认仅是现有权限标识的等价匹配，无权限语义扩张。

## 变更范围

- **权限名等价匹配**：`Permission.vue` 的端点小表分支与 `allow` 分支共用同一匹配规则；补 Vitest 组件/工具回归，覆盖真实裸枚举名、历史模块前缀、未登记端点、未授权、错误权限名、空列表、OPEN 与 `extractPermissionNames` 仍保留原始值。
- **已转化线索关联展示**：复用现有线索列表字段（`convertedCompanyId`/`convertedContactId`/`convertedOpportunityId`/`convertedTime`）及已有详情 API `GET /sales/lead/{id}`，在受 117 查看权限保护的“查看”入口打开详情，真实展示关联客户、联系人及可选商机状态，兼容历史空关联、仅部分关联、无商机（`null`）。若提供链接，客户链接复用已验证的 `/client/list?filters.id=<companyId>`（目标页数据接口 `GET /company/custom`，116），联系人链接复用 `/client/contacts?filters.id=<contactId>`（目标页数据接口 `GET /contact/search`，106），且仅在账号具备目标对象自身入口权限时渲染可点击链接；目标页仍执行其自身后端权限与数据范围，不绕过目标对象访问控制。
- **任务回执深链接**：`AiAssistantDrawer` 共享来源跳转函数的 `CONTACT_TASK` 分支改为跳转任务页既有 `#assist-task-<id>` 深链接；任务页 hash 监听打开既有 `ViewContactTaskModal`，继续经 `GET /contactTask/{id}` 受 `TASK_VIEW_TASK(404)` 保护；同一任务再次点击也重新打开；无效 hash/ID、撤权、删除均走既有后端拒绝/受控路径。补共享来源跳转函数 `CONTACT_TASK` 分支与任务页深链接回归。

## 非目标与边界

- 不新增依赖、不修改数据库迁移、不修改已有 API 契约/OpenAPI、不改后端权限规则与行级权限；不放宽撤权后的引用读取。
- 不重写 `extractPermissionNames`，不调整侧栏、首页、权限页等仍按历史模块前缀读取的消费者语义。
- 原四张卡的授权与补勾由主 Agent 收口处理；本卡只交付自身 OpenSpec 与修复提交及验证证据。
