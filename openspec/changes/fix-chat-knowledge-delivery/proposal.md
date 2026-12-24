# 修复真实聊天的知识库身份接线、故障辨识与中文 SSE

<!-- id: fix-chat-knowledge-delivery -->
<!-- tier: A -->

## 背景

真实 `POST /ai/chat/stream` 的异步检索在 `KnowledgeRetrievalServiceImpl.retrieve` 调用
`UserContextHolder.require()` 时，因为 JWT 认证只写 `BaseUnit` 且请求线程身份没有传播，抛
`IllegalStateException`。编排层又把异常按“正常零命中”降级，模型收不到知识规则。

同时 `/ai/chat/stream` 的响应 Content-Type 只有 `text/event-stream`，Spring MVC 的
`StringHttpMessageConverter` 默认用 ISO-8859-1 写字符串；`delta.content` 与 `sources.excerpt`
中的中文在 HTTP 原始字节里变成 `?`。落库正文是正确中文，但前端直接累加 SSE delta。

## 变更

- JWT 认证成功时按同一 `UserEntity` 写入 `UserContext(userId, roleId, deptId, NONE, realName)`，
  并把 deptId 放入 `BaseUnit` 角色；请求完成后同时清理两套 ThreadLocal，避免容器线程复用串号。
  补修：拦截器实现 `AsyncHandlerInterceptor`，在首次异步分发返回的
  `afterConcurrentHandlingStarted` 也清理两套身份，保留同步与终态 `afterCompletion` 清理；
  `aiChatExecutor` 仍在提交时捕获身份快照、worker 结束时恢复上下文。
- 复用既有 `MdcTaskDecorator` / `AsyncContextDecoratorConfig` 在提交时捕获快照并带到
  `aiChatExecutor` worker；特判 `afterCompletion` 不依赖 worker 的 finally 清理请求线程。
- `AiChatKnowledgeRetrievalService` 用 `RetrievalStatus` 区分 DISABLED/HIT/MISS/FAILED；端口异常、
  未就绪或返回值不一致时使用独立的故障提示和日志，不再伪装成正常零命中。
- 聊天 SSE 在建连前显式 `Content-Type: text/event-stream;charset=UTF-8`，使字符串转换器按 UTF-8
  写正文、来源摘要和断线续传 payload；冻结事件字段不变。
- 新增定向测试覆盖请求身份写入/清理、真实 executor 的提交快照与线程复用、故障/零命中区分、
  SSE UTF-8 正文/来源与 Last-Event-ID 重放；补修以真实 `JWTInterceptor` + `AiChatController`
  的 MVC 管线覆盖 SSE 初次分发返回时请求线程双清理、终态 asyncDispatch、同步、异常、同线程复用与无令牌请求。

## 非目标

- 不调整模型、提示词、问题/答案键、规则文档或评分口径。
- 不修复 `DELETE /knowledge/files/{id}` 的 `uploaded_file.is_deleted` 残留；只记录并隔离复跑。
- 不合并、不 push；分支交 Owner 审阅。

## 补修：旧账号缺部门认证兼容（dept-compat）

### 背景

`master` 的 JWT 拦截器只建立 `BaseUnit` 角色身份，部门由后续权限拦截器从可信用户记录补填；
`sys_user.dept_id` 在迁移中可空，旧测试夹具的账号也普遍不带部门。`0e80472e` 在 JWT 认证成功阶段
直接构造要求 `deptId > 0` 的 `UserContext`，使这些原本可正常走原 CRM 角色/端点权限的账号统一在
认证阶段被包装成 `10003 Token无效`。同时，本轮对真实 HTTP 活跃续传的复验发现旧连接完成回调会
误清理刚被 Last-Event-ID 接管的新连接。

### 变更

- JWT 认证与账号状态判定独立于部门范围上下文：有效 JWT、用户存在、状态闸通过后始终建立
  `BaseUnit` 原角色（`id/roleId`，可信记录的 `deptId` 原样透传）；只有可信用户记录满足冻结
  `UserContext` 正数契约时才建立契约上下文，不伪造部门、不修改冻结契约。认证失败/请求开始与结束
  均清理两套身份，避免线程复用串号。
- 权限拦截器不改：缺部门/无效部门旧账号仍走原 `PermissionsInterceptor` 状态闸 + `@RequirePermission`
  角色端点权限链，管理员 `roleId=1` 原权限保持不变。
- 缺部门/无效部门的知识库与业务检索无法取得合法 `UserContext` 授权上下文时安全降级：知识库检索走
  `FAILED` 提示且 `sources=0`，业务检索段跳过；模型请求不含私有/受限片段。正常 `MISS`、检索故障
  `FAILED`、`KB OFF` 的语义保持，第二源与知识库来源继续受既有授权链约束。
- 活跃续传：`AiChatServiceImpl` 只为当前绑定的 emitter 执行完成/超时/错误清理；续传成功后在新 emitter
  绑定同一清理守卫，旧连接完成不取消新流，未完成/超时/错误仍照旧安全清理。
- 测试补强：JWT 缺部门/无效部门/正常部门、管理员、冻结/离职、真实无效 token、同线程切换账号与
  认证失败清理、同步/SSE 首段/终态清理、Worker 快照恢复、权限拦截器缺部门角色允许/拒绝与管理
  员直通、知识库检索无授权上下文零数据访问、正常零命中/故障/KB关闭语义；新增
  `LegacyAccountDeptCompatibilityIT` 真 MySQL HTTP 回归并保留 `init_data.sql` 无部门旧账号；
  新增活跃续传 emitter 回调隔离单测。
- 隔离 MySQL 8.0.36 + 127.0.0.1 OpenAI-compatible SSE 模型替身验收私有库有权/无权、缺部门/无效
  部门、KB 关闭/MISS/FAILED、UTF-8 正文与来源、终态与活跃 Last-Event-ID 续传；外部模型 opt-in
  保持关闭并记录生效地址与配置。

### 非目标与边界

- 不修改 schema、迁移脚本、依赖、冻结契约/OpenAPI、权限政策或给存量账号分配真实部门；这些交
  Owner 另行拍板。
- 不改变 KBC-04 暂停推广结论；案例、题目、评分、引用对齐、文件删除仍按原卡范围单独处理。
- 仍不合并、不 push；分支交 Owner 审阅。

## 验收

- 隔离 MySQL + 本机真实 7B 模型的 T0/T1 复跑逐题取证。
- 真实 POST 入口有权/无权账号和线程复用探针通过；故障与零命中可区分。
- 中文正文、来源摘要和续传按原始 HTTP bytes 验证；记录未测项和是否继续暂停推广。
- 旧账号缺部门时普通 CRM 请求仍按原角色/端点权限允许或拒绝；真 MySQL 回归与隔离模型验收全绿，
  `merge-gate.sh --with-verify` 在最终 SHA 交出新报告并通过；冻结 OpenAPI/测试基线无差异。
