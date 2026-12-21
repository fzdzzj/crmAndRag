# CRM 浏览器验收链路规范差异

## ADDED Requirements

### Requirement: 权限名按实际枚举名精确匹配并兼容有效历史模块前缀

`Permission.vue` SHALL 对端点小表与 `allow` 使用同一权限名匹配规则：从用户权限名与所需权限名中去除有效历史模块前缀后，以实际权限枚举名做精确全等比较；裸枚举名保持可匹配。

#### Scenario: 真实裸枚举名授权账号可见

- **GIVEN** `getMyPermission` 返回 `mainPermissions: [{ permissionsName: "CUSTOMER_ADD_COMPANY" }]`
- **WHEN** 某入口使用端点 `POST /sales/lead/convert`（历史小表值为 `customer:CUSTOMER_ADD_COMPANY`）或 `allow: ['CUSTOMER_ADD_COMPANY']`
- **THEN** 该入口渲染，不因前端历史模块前缀差异被隐藏

#### Scenario: 历史模块前缀响应与裸名所需权限等价

- **GIVEN** 用户权限名为 `customer:CUSTOMER_UPDATE_CUSTOMER_COMPANY` 或 `sales:CUSTOMER_UPDATE_CUSTOMER_COMPANY`
- **WHEN** 所需权限为 `CUSTOMER_UPDATE_CUSTOMER_COMPANY` 或 `customer:CUSTOMER_UPDATE_CUSTOMER_COMPANY`
- **THEN** 枚举段一致时匹配成功

#### Scenario: 未授权、错误权限名与空列表 fail-closed

- **GIVEN** 用户无对应权限枚举、仅有前缀不同但枚举不同的错误权限名、权限列表为空或未加载
- **WHEN** 入口需要某已登记端点或 `allow`
- **THEN** 入口不渲染

#### Scenario: 未登记端点与 OPEN 端点保持原语义

- **GIVEN** 端点未登记于运行期小表或登记值为 `null`（OPEN）
- **WHEN** 任意权限列表（包括空列表）下渲染该入口
- **THEN** 未登记端点不渲染并只告警一次；OPEN 端点放行

#### Scenario: 共享提取函数保持原始前缀

- **GIVEN** `PermissionGrouped` 含 `permissionsName: "customer:CUSTOMER_QUERY_COMPANY"` 与裸枚举项
- **WHEN** 调用 `extractPermissionNames`
- **THEN** 返回原始字符串，不剥离模块前缀，侧栏等前缀消费者行为不变

### Requirement: 已转化线索从查看权限入口展示真实关联

已转化线索 SHALL 在受现有查看权限保护的入口中，通过现有线索详情 API 展示真实的客户、联系人及可选商机关联，并对历史空关联、仅部分关联与未创建商机的记录保持可用。

#### Scenario: 授权账号在转化、刷新、重开详情后可核对真实关联

- **GIVEN** 具备 `GET /sales/lead/{id}`（`CUSTOMER_VIEW_COMPANY`，117）的账号打开已转化线索的查看入口
- **WHEN** 线索刚完成一键转化、页面刷新后或关闭并重新打开详情
- **THEN** 详情经 `GET /sales/lead/{id}` 展示数据库回填的 `convertedCompanyId`、`convertedContactId` 与 `convertedOpportunityId`（未创建商机时明确为空/未创建），不修改已有关联 ID

#### Scenario: 缺少查看权限不提供关联入口

- **GIVEN** 账号仅有新增/查询权限而无 `CUSTOMER_VIEW_COMPANY`（117）
- **WHEN** 查看线索列表
- **THEN** 受 117 保护的查看入口不渲染，且详情 API 仍由既有后端权限拒绝，不暴露关联回执

#### Scenario: 历史空关联与部分关联兼容

- **GIVEN** 已转化线索的 `convertedCompanyId`、`convertedContactId`、`convertedOpportunityId` 中任意字段为空
- **WHEN** 打开详情
- **THEN** 页面不崩溃、不生成无效链接，已存在的关联仍真实展示，缺失项显示为未关联/未创建

#### Scenario: 关联链接保持目标对象自身访问权限

- **GIVEN** 详情提供关联跳转
- **WHEN** 渲染客户或联系人链接
- **THEN** 仅当账号具备目标页自身入口权限（客户 `GET /company/custom`，116；联系人 `GET /contact/search`，106）时提供跳转，目标页复用既有 `/client/list?filters.id=<companyId>` 或 `/client/contacts?filters.id=<contactId>` 定位，目标后端仍独立鉴权

### Requirement: 任务回执引用对齐任务页既有深链接

AI 助手待确认动作回执中 `CONTACT_TASK` 引用 SHALL 对齐任务页既有 `#assist-task-<id>` 深链接打开真实任务详情，并在同一任务再次点击时仍可打开；撤权、删除或无效 ID 继续走既有受控路径。

#### Scenario: 已在任务页或从其他页面进入均打开同一任务详情

- **GIVEN** 真实后端确认动作后返回 `references: [{ type: "CONTACT_TASK", id: <taskId>, name: "..." }]`
- **WHEN** 用户在任务页或其他业务页面点击该引用标签
- **THEN** 路由到达任务页并带 `#assist-task-<taskId>`；任务页经 `GET /contactTask/{id}` 打开“查看联络任务详情”弹窗，弹窗展示的条目 ID 与回执引用 `<taskId>` 一致

#### Scenario: 相同任务再次点击仍重新打开详情

- **GIVEN** 已打开过某任务详情并关闭弹窗，当前路由仍为同一任务的 `#assist-task-<id>`
- **WHEN** 再次点击同一回执引用
- **THEN** 详情弹窗重新打开同一任务，不因路由未变化而被忽略

#### Scenario: 历史状态核对与受控拒绝路径保持

- **GIVEN** 已提交动作重新进入历史会话，或任务已撤权、已删除、引用 ID 无效
- **WHEN** 点击“核对状态”或尝试通过深链接打开详情
- **THEN** 历史核对仍经现有状态 API 返回真实状态与可用引用；撤权返回既有权限拒绝、引用隐藏；删除或无效 ID 不展示受保护任务数据，不绕过 `TASK_VIEW_TASK(404)` 校验
