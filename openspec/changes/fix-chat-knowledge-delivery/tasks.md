# 任务清单 · 聊天的知识库身份、故障辨识与中文 SSE

<!-- id: fix-chat-knowledge-delivery -->

## 任务组 1 · 身份接线与故障语义

- [x] 读取上一轮交接、原始证据和身份/SSE 代码，核对 master@9e483d6c 后从权威树
  `feature/fix-chat-knowledge-delivery` 开执行分支。
- [x] 修复 JWT 到 `UserContextHolder` 的认证身份写入，并在请求 afterCompletion 清理两套身份；
  既有 `aiChatExecutor` 快照传播由回归测试锁定。
- [x] 将 `AiChatKnowledgeRetrievalService` 的故障与正常零命中分成 FAILED/MISS/HIT/DISABLED，
  故障向模型使用独立提示并保留日志。

## 任务组 2 · SSE 与回归

- [x] `/ai/chat/stream` 建立 `text/event-stream;charset=UTF-8`；测试覆盖中文正文、来源摘要和
  Last-Event-ID 重放（含活跃流切换与终态重放）。
- [x] 隔离 MySQL 8.0.36 + 本机 `lead-pilot-deepseek-r1:7b` 复跑 T0/T1；T0/T1 用不同 PRIVATE KB
  且轮换成员访问，不靠 DELETE 缺陷做隔离；私有库有权/无权账号核对模型上下文。
- [x] 人工逐题按锁定答案键评分，判断 T0 是否可靠、T1 是否示例串用/错误断言/引用失效。

## 任务组 3 · 证据与交付

- [x] 运行 Spotless、定向测试与全量 surefire，记录真实退出码（如受环境/剩余门禁影响，交接中如实写）。
- [x] 整理证据 SHA-256、命令退出码、逐题判定、未测项和推广结论，写协作树
  `work/handoff-fix-chat-knowledge-delivery.md`，在 branch 提交；不 merge/push。

## 任务组 4 · 补修：请求线程认证身份生命周期（follow-up）

- [x] 以真实 `JWTInterceptor` + `AiChatController` + `RequestTraceFilter` 的 MVC 管线复现并修复
  SSE 初次分发返回时请求线程残留 `BaseUnit`/`UserContextHolder`；实现 `AsyncHandlerInterceptor`
  的 `afterConcurrentHandlingStarted` 清理，保留同步/终态 `afterCompletion`；覆盖同步、SSE 初次分发、
  终态 asyncDispatch、Last-Event-ID 续传、异常收尾、同线程复用另一合成账号及无令牌请求，并补强
  `aiChatExecutor` 提交捕获与 worker 正常/异常恢复断言。
      补勾依据：`mvn -B -ntp -o -Dtest=JWTInterceptorTest,JWTInterceptorAsyncLifecycleTest,AiChatExecutorContextPropagationTest,MdcTaskDecoratorTest,AiChatControllerSseCharsetTest,AiChatKnowledgeRetrievalServiceTest,AiChatControllerValidationTest,AiChatServiceImplTest test` exit 0，81/0/0/0；绿日志 `work/evidence-fix-chat-knowledge-delivery-followup/logs/green-targeted-tests.log` SHA-256 `2c2aa7ba5b0417019252703a5426b599c88e819e739aa19ff19d87bfe637d6cd`；红灯（基线 `0e80472e`）同命令 `JWTInterceptorAsyncLifecycleTest` exit 1、initial SSE 两套 present=true，日志 `work/evidence-fix-chat-knowledge-delivery-followup/logs/red-jwt-async-lifecycle.log` SHA-256 `6f05770d8237af518297b9ae67dd211bb90df4e384c0f0712eefe33685726928`。
- [x] 以隔离 MySQL 8.0.36、合成账号与 127.0.0.1 OpenAI-compatible SSE 模型替身验收原修复：私有库有权
  账号 SSE 来源与模型上下文一致，无权账号两处均无私有片段；KB 关闭、正常空结果、检索端口故障分别
  走 DISABLED/MISS/FAILED 提示；核对原始 SSE 中文正文/来源摘要与终态 Last-Event-ID 重放，活跃流切换
  由真实 MVC 管线的 `AiChatControllerSseCharsetTest` 核对；模型出站仅回环、`RAG_BENCHMARK_REAL=0`。
      补勾依据：`$env:RAG_BENCHMARK_REAL='0'; mvn -B -ntp -o test-compile failsafe:integration-test failsafe:verify -Dit.test=ChatKnowledgeDeliveryFollowupIT -Dfollowup.evidence.dir=D:/code/crmAndRag/work/evidence-fix-chat-knowledge-delivery-followup/evidence -Dfollowup.fixture=D:/code/crmAndRag/work/evidence-fix-chat-knowledge-delivery/fixtures/lead-reconvert-rule-T0.md` exit 0，1/0/0/0；日志 `work/evidence-fix-chat-knowledge-delivery-followup/logs/followup-it.log` SHA-256 `52a7a8f75bf21e9c1c359ca8a7d9c6045631d02786d5d7968c6ecc76fff5d50c`；结果 JSON `work/evidence-fix-chat-knowledge-delivery-followup/evidence/followup_acceptance.json` SHA-256 `b75148e88cb672c9c3068eb1fd62bcb5f495bfa10622d4bee1f7bb7290b7077e`（32 项 checks 全 true）；临时取证 IT 留档 `work/evidence-fix-chat-knowledge-delivery-followup/ChatKnowledgeDeliveryFollowupIT.java` SHA-256 `3e06a65b67fe9270387a55d4af9b76b57291b31b62db3f80f7e5bc83518a1b2f`，已从源码树移除。
