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

## 补修：活跃续传连接替换清理竞态（sse-resume-race）

### 背景

`ed8897ee` 的当前 emitter 守卫把“读取当前连接、读取完成标记、执行清理”拆成多个无保护的步骤。
旧连接回调读取到旧 emitter 仍是当前连接后，实际续传可以持 `ActiveStream` 锁完成新 emitter
绑定；旧回调继续执行 `cleanup` 时会释放仍活跃 generation 的模型订阅、标记终态并移出注册表。
既有单测仅覆盖“切换完成后才触发旧回调”的顺序，未覆盖该交错。

### 变更

- 将连接校验与终态认领放入续传切换使用的同一 `ActiveStream` 监视器边界；`tryMarkFinished`
  与续传检查/替换共享同一同步边界，旧完成/超时/错误回调仅在仍是当前连接且成功认领终态后
  才执行清理。清理拆成“尝试认领后清理”和“已认领后的唯一清理”，终态认领先完成时续传只
  重放缓冲并关闭，不再绑定旧连接或重复收尾。
- 续传在同一个监视器内先为替换连接注册完成/超时/错误回调，再执行缓冲重放与 emitter 切换；
  新连接提前完成的回调只会看到旧连接，不会误清理。重复或并发续传串行化，只有最后当前
  emitter 能认领终态；当前连接真正断开时仍释放订阅、落库中断终态并移出注册表。
- 新增不依赖旧守卫暂停点的永久并发回归用例：以外部订阅 dispose 为暂停边界，断言“续传先
  完成替换则维持活跃”与“清理先认领则终态重放关闭”两种合法顺序；覆盖先清理后续传、替换
  回调发布前注册、并发切换只保留一个当前 emitter 及终态只收尾一次。

### 非目标与边界

- 不修改旧账号、数据授权、UTF-8 SSE、事件名/顺序/payload 字段、旧账号认证兼容、schema、
  迁移、依赖、OpenAPI、冻结契约、权限政策或测试基线；KBC-04 保持暂停推广。
- 合并与 push 仍由 Owner 授权。

## 补修：SSE 写失败清理归属（sse-write-failure）

### 背景

`b8eeb49f` 已把旧连接回调与续传切换放进同一个 `ActiveStream` 同步边界，但心跳和正文发送
失败后的清理没有携带“失败属于哪个 emitter”的信息。写出器释放锁后、清理认领终态前，续传可
先绑定新 emitter；旧连接的迟到心跳或 delta 写失败仍会释放模型订阅、标记终态并移除活跃流。
旧连接的失败 delta 也未进入事件缓冲，续传重放会遗漏该业务帧。

### 变更

- 新增发送失败守卫，在同一 `ActiveStream` 监视器内比较失败 emitter 与当前 emitter，并在属于
  当前连接时调用 `tryMarkFinished()` 认领终态。已被替换连接的失败直接忽略且不清理新连接；
  当前连接的失败先认领时仍只由最早认领者执行一次指标、断开订阅和移除流。
- 心跳发送前在同一同步边界取得目标 emitter，失败后交回守卫核验归属。正文发送失败时，失败
  业务帧在释放写出锁前按已分配事件 ID 写入缓冲；续传先接管时由既有重放把该帧按顺序交付一次，
  后续 delta 和 done 继续正常交付；当前连接认领终态时移除该未交付帧，保留既有终态重放语义。
- 新增 `AiChatSendFailureResumeRaceTest` 覆盖心跳与正文写失败的“续传先接管/当前连接先认领”
  两种顺序，并补强 `AiChatResumeRaceTest`：连续换连后的旧完成/超时/错误回调不得清理新流，
  正常模型完成仍只落库、完成当前 emitter 一次，迟到回调不重复收尾。

### 非目标与边界

- 不改变 SSE 事件名、字段、事件 ID 语义或旧账号/私库授权行为；外部模型 opt-in 保持关闭。
- 不修改 schema、依赖、冻结契约、OpenAPI 或测试基线；KBC-04 继续暂停推广。
- 合并与 push 仍由 Owner 授权。

## 补修：满缓冲失败帧重放窗口（sse-replay-buffer）

### 背景

`74c4e3a8` 把发送失败的业务帧先写入正常缓冲，再由失败守卫在认领终态后移除。缓冲达到条数或字节上限时，失败帧入库触发的最旧事件淘汰已经发生，随后失败帧被移除，原本仍在窗口里的已交付事件缺失：主审 `ReplayWindowProbe` 在 `b8eeb49f` 保留 1000/1000、4/4，`74c4e3a8` 只剩 999/1000、2/4。另核对发现 start/meta/sources/title 由服务层直接调用写出器，失败时会留下未裁决的失败帧且不认领终态。

### 变更

- 缓冲区分“已提交事件”和“待判定失败帧”：失败帧暂存时不参与容量淘汰；当前连接先认领终态时只移除该失败帧，既有窗口完整保留；续传先接管时按既有条数和字节上限把失败帧并入窗口，再按 Last-Event-ID 有序重放一次并继续同一次生成。
- 续传重放本身失败时不提交失败帧、不切换 emitter；旧连接守卫随后仍可认领终态并保留既有窗口。续传遇到已认领终态的流时丢弃待判定失败帧，仅重放已提交事件。
- start/meta/sources/title 改走 `AiChatStreamLifecycle.sendBufferedEvent` 的统一失败守卫；起始或标题写失败会认领终态、清理一次、不启动模型，保留的 generation 仍可供 Last-Event-ID 终态重放。
- 新增条数/字节上限（接近与达到）与重放失败回归；原心跳/正文写失败与生命周期回归、隔离 MySQL + 回环模型真实 HTTP 验收在最终 SHA 复跑。

### 非目标与边界

- 不改 SSE 事件名、字段、事件 ID 语义、正常超限淘汰与缓冲上限；不改旧账号、私库授权、UTF-8、schema、依赖、冻结契约、OpenAPI 或测试基线；外部模型 opt-in 保持关闭。
- 不合并、不 push；KBC-04 继续暂停推广。

## 验收

- 隔离 MySQL + 本机真实 7B 模型的 T0/T1 复跑逐题取证。
- 真实 POST 入口有权/无权账号和线程复用探针通过；故障与零命中可区分。
- 中文正文、来源摘要和续传按原始 HTTP bytes 验证；记录未测项和是否继续暂停推广。
- 旧账号缺部门时普通 CRM 请求仍按原角色/端点权限允许或拒绝；真 MySQL 回归与隔离模型验收全绿，
  `merge-gate.sh --with-verify` 在最终 SHA 交出新报告并通过；冻结 OpenAPI/测试基线无差异。

## 补修：旧心跳迟到误提交新连接失败帧（sse-retired-heartbeat）

### 背景

`7f3db165` 的 `AiChatSendFailureGuard.handle` 在 stale 分支无条件提交待判定失败帧。旧连接已失败的心跳守卫迟到、
而新连接刚发生 delta 写失败时，旧守卫会提交新连接的待判定帧并触发容量淘汰；新连接随后认领终态并移除自己的
失败帧，原可重放的已交付历史出现缺口。主审 `RetiredHeartbeatReplayWindowProbe` 在 `7f3db165` exit 1：条数
1000→999、容量 4→2；旧心跳先处理的对照组通过。

### 变更

- `AiChatSendFailureGuard.handle` 的 stale 分支不再修改缓冲或流状态；只有当前连接可认领终态、移除自己的失败帧并
  执行唯一一次清理。`AiChatSseEventWriter.resume` 仍在重放成功并绑定新连接时提交待判定失败帧。
- 新增 `AiChatSendFailureResumeRaceTest` 确定性用例：旧心跳写失败后暂停→续传绑定新连接→新连接 delta 写失败并
  暂存→放行旧守卫→新连接认领终态并重放。用同一个 `Last-Event-ID` 比较条数/容量两组完整事件 ID 与顺序，并验证
  重放失败不提交、不换连，当前连接失败只清理一次。
- 在最终 SHA 复跑四个探针、定向生命周期回归、隔离 MySQL + 回环模型真实 HTTP 验收及干净门禁；外部模型 opt-in
  保持关闭，结果与证据见协作树交接。

### 非目标与边界

- 不改 SSE 事件名、字段、事件 ID 语义、正常超限淘汰、缓冲上限或旧账号/私库授权、UTF-8；不改 schema、依赖、
  冻结契约、OpenAPI 或测试基线。
- 不合并、不 push；KBC-04 继续暂停推广。

## 补修：正常收尾认领终态后最终事件写失败清理（sse-final-event-cleanup）

### 背景

终审探针 `FinishedStreamSendFailureProbe` 在 `1a88e8bc` 上发现：`AiChatStreamFinalizer.finishStreamNormally`
在发送最后的 `thinking(finished=true)`、`references`、`done` 前已调用 `tryMarkFinished()` 认领终态；随后
`thinking` 或 `references` 写失败时，`AiChatSendFailureGuard` 因 `tryMarkFinished()` 返回 false 而不执行
`disposeSubscription` 与 `registry.remove`，`finishStreamNormally` 又直接早返回跳过尾部 `aiStreamRegistry.remove`，
导致订阅未释放、活跃流残留；`done` 写失败虽走过尾部 `remove`，但也漏掉 `disposeSubscription`。

### 变更

- `AiChatStreamFinalizer.finishStreamNormally` 在认领终态后以 `try/finally` 收尾：仅在 `done` 发送成功并完成
  emitter 时记 `completed=true`，否则（`thinking(finished=true)`、`references`、`done` 任一写失败或异常退出）
  释放订阅一次；无论成功或失败均按 `ActiveStream` 条件移除注册表。正常完成路径仍保持 `disposeCalls=0`。
- `AiChatSendFailureResumeRaceTest` 新增 5 条回归，覆盖 `thinking(finished)` / `references` / `done` 写失败、
  正常完成与重复回调、`ActiveStream` 条件移除、原重放窗口事件 ID 与顺序完整以及旧连接迟到心跳失败隔离。
- 补正本卡 `tasks.md` 最早 8 项的逐条证据留痕；在新最终 SHA 上复跑四个归档探针、`FinishedStreamSendFailureProbe`、
  定向生命周期回归、隔离 MySQL + 回环模型真实 HTTP 验收、全量 `merge-gate.sh --with-verify`、双树机械核对与
  冻结面检查。

### 非目标与边界

- 不改 SSE 事件名、字段、事件 ID 语义、缓冲上限、旧账号/私库授权或 UTF-8；不改 schema、依赖、冻结契约、
  OpenAPI 或测试基线。
- 不合并、不 push；KBC-04 继续暂停推广。
