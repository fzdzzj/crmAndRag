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
