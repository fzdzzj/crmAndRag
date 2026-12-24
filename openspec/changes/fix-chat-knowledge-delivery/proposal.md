# 修复真实聊天的知识库身份接线、故障辨识与中文 SSE

<!-- id: fix-chat-knowledge-delivery -->
<!-- tier: B -->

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

## 验收

- 隔离 MySQL + 本机真实 7B 模型的 T0/T1 复跑逐题取证。
- 真实 POST 入口有权/无权账号和线程复用探针通过；故障与零命中可区分。
- 中文正文、来源摘要和续传按原始 HTTP bytes 验证；记录未测项和是否继续暂停推广。
