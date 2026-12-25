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

## 任务组 5 · 旧账号缺部门认证兼容与真实活跃续传复验（dept-compat）

- [x] 未改旧夹具复现真 MySQL HTTP 红灯并核对master/feature认证、schema与调用链：未改动
  `4801fb24` 上 `PermissionControllerIT` 4/4 失败（均 `10003`），原始 `merge-gate.sh --with-verify`
  exit 1，10 个既有 IT 类共 36 条失败全为 `10003`；无第二种根因。
      补勾依据：`PermissionControllerIT` exit 1（4/4 失败）日志 `work/evidence-fix-chat-knowledge-delivery-dept-compat/logs/red-permission-controller-it.log` SHA-256 `20611237d13f94bbd4c5dfc3925a07de2e218740eb6d6ee6a2a177bb57feced3`；原始门禁 exit 1 日志 `work/evidence-fix-chat-knowledge-delivery-dept-compat/logs/red-merge-gate-with-verify.log` SHA-256 `39766633b2dceb8eebd0e7ad8255c4a22c557057bd3c2ce32ade0f3144a344da`；归档失败报告与机器汇总 `work/evidence-fix-chat-knowledge-delivery-dept-compat/evidence/red_failsafe_summary.json` SHA-256 `9096aaca38c5992af12f01fbac8cb6fbe1268ccdb1ac51924cfbaaaf8486be68`；账号与调用链分析 `work/evidence-fix-chat-knowledge-delivery-dept-compat/evidence/red_baseline_account_map.md` SHA-256 `58131c466ca9969af8f964dfed7f1001b5d7c1ab4959e7abb8e4a97078b3405d`。
- [x] JWT 认证与状态判定独立于部门范围上下文：保留 `BaseUnit` 原角色与可信部门原值，仅在可信用户记录满足
  `UserContext` 正数契约时建立契约上下文；缺部门/无效部门仍走原 CRM 状态闸与 `@RequirePermission` 角色权限；
  权限失败/请求生命周期结束清理两套身份；知识库/业务检索无合法授权上下文时 FAILED 降级且 `sources=0`，保留
  `MISS`/故障/`KB OFF` 语义；未改 schema、依赖、冻结契约或权限政策。
      补勾依据：补修后真库定向 `-Dit.test=PermissionControllerIT,PermissionsInterceptorStatusIT,CustomerCompanyControllerIT,CustomerReingestControllerIT,PermissionApplyReportIT,DynamicConfigTierAclIT,PromptTemplateControllerIT,AiTokenUsageControllerIT,CostKeyChangeRequestIT,WriteChainRegressionIT,LegacyAccountDeptCompatibilityIT` exit 0，44/0/0/0；日志 `work/evidence-fix-chat-knowledge-delivery-dept-compat/logs/green-legacy-it-targeted.log` SHA-256 `4d10d23bdb35c0f2eba55a80e743b1c3e3b398f3ce7d16a5950ed6790e5d4ca7`；定向单测 exit 0，98/0/0/0，日志 `work/evidence-fix-chat-knowledge-delivery-dept-compat/logs/green-unit-targeted.log` SHA-256 `b83bc68faf489e37aa6f660e961c3d60f601a7cd0989f4ac93b737a0ffb6c857`。
- [x] 真 HTTP 活跃续传复验发现并修复独立根因：旧连接完成回调清理已接管的新活跃流；回调改为仅当前绑定
  emitter 生效，续传成功后向新 emitter 绑定同一守卫，旧连接完成/超时/错误不再取消新流；新增回调隔离单测。
      补勾依据：隔离 MySQL+回环模型验收 `mvn -B -ntp -o test-compile failsafe:integration-test failsafe:verify -Dit.test=ChatKnowledgeDeliveryDeptCompatIT -Ddeptcompat.evidence.dir=... -Ddeptcompat.fixture=...` exit 0，1/0/0/0；日志 `work/evidence-fix-chat-knowledge-delivery-dept-compat/logs/acceptance-dept-compat-it.log` SHA-256 `27c3505df142dc021e18c56adfd8a574206b2ecd232d49d8fea8aecf25441660`；结果 JSON `work/evidence-fix-chat-knowledge-delivery-dept-compat/evidence/dept_compat_acceptance.json` SHA-256 `e847a9dc238f1f3a8f86606ae4ce1c74885596be416bcf577d9cb450952e256f`（48 项 checks 全 true，含活跃/终态续传、缺部门/无效部门安全降级、私有库两侧、UTF-8、回环模型）；首轮红灯独立根因留证 `work/evidence-fix-chat-knowledge-delivery-dept-compat/evidence/active_resume_pre_fix_observation.md` SHA-256 `3fa3dca5ace19e1d512f65fe1e53131f7fd454047b9bda9d824dba207fe1e8e0`；临时验收 IT 原文留档 `work/evidence-fix-chat-knowledge-delivery-dept-compat/ChatKnowledgeDeliveryDeptCompatIT.java` SHA-256 `1d6e1d210c579ecabed82e9f8242a7519da65f0055e04782fda5c30d2505483e`，已从源码树移除。
- [x] 复查冻结 OpenAPI、冻结契约与测试基线差异，确认补修未触碰这些文件（`git diff --exit-code master -- ...` exit 0）。
      补勾依据：差异检查日志 `work/evidence-fix-chat-knowledge-delivery-dept-compat/logs/contract-baseline-diff.log` SHA-256 `192ef19319c624eeb58c3a873a83273c11958ccc80a595f62b424879e9353c32`，exit 0 且无输出。

## 任务组 6 · 补修：活跃续传连接替换清理竞态（sse-resume-race）

- [x] 在未改候选 `ed8897ee` 上复现竞态并保留顺序对照；新增永久回归用例以外部订阅 dispose 边界稳定触发，断言两种合法执行顺序，旧候选 4 例中 2 例失败。
      补勾依据：未改候选外部暂停点探针 `work/evidence-fix-chat-knowledge-delivery-sse-resume-race/logs/red-probe-unchanged-ed8897ee-external-boundary.log` SHA-256 `48268f359c6d921292fb386bd8f1c813bce126ba83e4f966c40ec6562356c6ea`（顺序对照 true、并发竞态 false、java_exit=1）；未改候选回归 `logs/red-targeted-race-test-ed8897ee.log` SHA-256 `aafa45dceafdaabb06d3962ed202888f15a357efc69aa99e8a7de254bb905e69`（Tests run 4, Failures 2）；修复后探针 `logs/green-probe-fixed-worktree.log` SHA-256 `fe5cdcddcd2bce7e611f4978205fb1479c8887194a11396c7137e45e1b019fc5`（顺序对照/并发竞态均 true、java_exit=0）；探针原文 `EmitterSwitchRaceProbe.java` SHA-256 `01bc974d466a19425d5ab0909fb4470605fa586865c3f58e333e1de8a8d315f4`。
- [x] 将当前连接校验与终态认领放在续传切换的同一同步边界；续传先注册新连接回调再重放/切换，清理先认领时续传走终态重放关闭；覆盖完成/超时/错误旧回调、当前连接清理、重复并发切换与终态只收尾一次。
      补勾依据：`mvn -B -ntp -o -Dtest=AiChatResumeRaceTest,AiChatResumeEmitterCallbackTest,AiChatStreamTerminalGuaranteeTest,AiChatStreamLifecycleHeartbeatTest,AiChatStreamLifecycleTimeoutTest,AiChatServiceImplTest test` exit 0，48/0/0/0；日志 `work/evidence-fix-chat-knowledge-delivery-sse-resume-race/logs/green-targeted-lifecycle-unit.log` SHA-256 `d1a4090fd1b53a0ac5c53c6f6f2ef903c01d3f918e53401bf80e9130eb13b626`；`mvn -B -ntp -o compile pmd:check` exit 0，日志 `logs/precommit-compile-pmd.log` SHA-256 `165a94e81d6de38868b344ab53a731ccd8a16c287d96819c3a5b27d7c6a9abc1`。
- [x] 在隔离 MySQL 8.0.36、合成账号/规则、127.0.0.1 OpenAI-compatible 模型替身复验真实 HTTP 活跃与终态 Last-Event-ID、UTF-8 中文正文/来源、缺部门旧账号与私库授权、实际模型请求和 sources；外部真跑 opt-in 保持关闭。
      补勾依据：`mvn -B -ntp -o test-compile failsafe:integration-test failsafe:verify -Dit.test=ChatKnowledgeDeliverySseResumeRaceIT -Dsserace.evidence.dir=... -Dsserace.fixture=...` exit 0，1/0/0/0；日志 `work/evidence-fix-chat-knowledge-delivery-sse-resume-race/logs/acceptance-sse-resume-race-it.log` SHA-256 `823157ae3b19ece5377e339720d17e6f5ba3223a1d178406d4f2e12309638673`；结果 JSON `evidence/acceptance/sse_resume_race_acceptance.json` SHA-256 `63134e7c602978eeb9dc9e1d59d1848a72f084b148458b1e8a9cde000e8d422a`（48/48 checks true；MySQL 8.0.36；`RAG_BENCHMARK_REAL=0`、`RAG_VISION_PDF_REAL=0`、模型 base-url `http://127.0.0.1:58169/v1`）；临时验收 IT 留档 `archive/ChatKnowledgeDeliverySseResumeRaceIT.java` SHA-256 `bddfb378a2634cb43deace630653cf2528aed5a085c5dc85436a5872d909bad7`，已从源码树移除。

## 任务组 7 · 补修：SSE 写失败清理归属（sse-write-failure）

- [x] 用主审心跳/正文失败探针和新增可控顺序用例复现两类旧连接发送失败误清理新流；未改候选探针均 exit 1，新增 `AiChatSendFailureResumeRaceTest` 4 例中 2 例失败（另 2 例为当前连接先认领的对照）。
      补勾依据：基线 `b8eeb49f` 原探针日志 `work/evidence-fix-chat-knowledge-delivery-sse-write-failure/logs/red-heartbeatresumeprobe-baseline-b8eeb49f.log` SHA-256 `a364da356ad5f895568e70564ee29b8bdbb0c7903a0b99f575224f55af72ad59`、`logs/red-bufferedsendresumeprobe-baseline-b8eeb49f.log` SHA-256 `d9fb02b9061ab2ac97ac6ffd897ef0b7db1e0fdfeaeaebf46152c38b51048f3c`（均 `java_exit=1`）；未改候选回归日志 `logs/red-send-failure-test-baseline-b8eeb49f.log` SHA-256 `7ef7f57045442e5396d802aebf5094792081ee4ca769bf660a2aa8aa080e76ea`（4 例 2 failures）。原探针与日志归档 `archive/main-audit/`；本轮探针原文 SHA-256 分别为 `70b7a49c9c6df74c3bc5e21167a3b9987c758b08fac6dc9295ee7ce5fa97d5a0`、`80c942b71fcbb94889717ca558f85689f87a8fdeeca3b6f8e7270c2e55430753`。
- [x] 将心跳/正文写失败归属核验与终态认领放在同一 `ActiveStream` 监视器边界：续传先接管时旧连接失败不清理新流，失败 delta 在缓冲中按事件 ID 顺序重放一次，后续 delta 和 done 正常交付；当前连接先认领时只清理一次并保留既有终态重放。补充连续换连、旧完成/超时/错误回调与正常模型完成只清理一次的回归。
      补勾依据：修复后原心跳/正文探针 `logs/green-heartbeatresumeprobe-worktree.log` SHA-256 `71b8848dd5cbed5f8fb3aeed528aa9d6c16e4da6db2ce45b25dca0d85e2cdd08`、`logs/green-bufferedsendresumeprobe-worktree.log` SHA-256 `cd968d354610e26f0862ff349a8ed090ff44282cd556205afb6ac9c3cd482793`（均 `java_exit=0`）；`mvn -B -ntp -o -Dtest=AiChatResumeRaceTest,AiChatResumeEmitterCallbackTest,AiChatSendFailureResumeRaceTest,AiChatStreamTerminalGuaranteeTest,AiChatStreamLifecycleHeartbeatTest,AiChatStreamLifecycleTimeoutTest,AiChatServiceImplTest test` exit 0，53/0/0/0，日志 `logs/green-targeted-lifecycle-send-failure.log` SHA-256 `1c0e0e6a45b538021f066dd973725950d21601cbd4735ecdd43d5229cd0008d4`；`mvn -B -ntp -o compile pmd:check` exit 0，日志 `logs/precommit-compile-pmd.log` SHA-256 `99fcf37ecd3fb38745ce7ee94d358bcf71a9b4ef490c1fca60b7d9eca38bc1b7`。
- [x] 在候选工作树用隔离 MySQL 8.0.36、合成账号/规则、127.0.0.1 OpenAI-compatible 模型替身复跑真实 HTTP 活跃/终态 Last-Event-ID、UTF-8 中文正文/来源、私库有权/无权与缺部门旧账号；外部真跑 opt-in 保持关闭。
      补勾依据：`mvn -B -ntp -o test-compile failsafe:integration-test failsafe:verify -Dit.test=ChatKnowledgeDeliverySseResumeRaceIT -Dsserace.evidence.dir=... -Dsserace.fixture=...` exit 0，1/0/0/0；日志 `logs/acceptance-candidate-it.log` SHA-256 `225a8b7f24bf173e3f623308e089306909e66d1ddd4ae3cf8ff1040418837c3c`；结果 JSON `evidence/acceptance-candidate/sse_resume_race_acceptance.json` SHA-256 `22e87272f35635315e4f51a7c6db016d18467447c9e2029228e7c8ee3259d9c4`（48/48 checks true；MySQL 8.0.36；`RAG_BENCHMARK_REAL=0`、`RAG_VISION_PDF_REAL=0`、生效 base-url `http://127.0.0.1:52424/v1`）；临时验收 IT 留档 `archive/ChatKnowledgeDeliverySseResumeRaceIT.java` SHA-256 `bddfb378a2634cb43deace630653cf2528aed5a085c5dc85436a5872d909bad7`，已从源码树移除。最终提交后的同树复跑与全量门禁结果见协作树交接。

## 任务组 8 · 补修：满缓冲失败帧重放窗口（sse-replay-buffer）

- [x] 复跑主审 `ReplayWindowProbe` 确认根因：未改 `b8eeb49f` 条数/容量两组终态重放保留 1000→1000、4→4（`probe_exit=0`），未改 `74c4e3a8` 只剩 1000→999、4→2（`probe_exit=1`）；失败帧写正常缓冲先触发最旧事件淘汰，随后失败守卫移除失败帧导致历史窗口缺口。
      补勾依据：本轮日志 `work/evidence-fix-chat-knowledge-delivery-sse-replay-buffer/logs/replay-window-b8eeb49f.log` SHA-256 `13fa2fe04b3fd6048354fefbbbff97c171a286260e0a8cb6e4385bb09f23e518`、`logs/replay-window-74c4e3a8.log` SHA-256 `6517c3c9798731b62184b30bbb60e00dec44a3f71dd5a200e9183e25dc8bdfcd`；探针原文 `archive/ReplayWindowProbe.java` SHA-256 `9209f201fc80698c40dc733c96a88384685d296cd429bc91247c563e33160d3c`。
- [x] 缓冲拆为已提交事件与待判定失败帧：失败帧暂存不触发容量淘汰；当前连接先认领终态时失败帧不重放、既有窗口完整保留并只清理一次；续传先接管时把失败帧并入既有条数/字节上限后按 Last-Event-ID 有序重放一次，后续 delta/done 继续同一次生成；重放本身失败不提交失败帧、不切换 emitter。新增满缓冲条数/字节（接近与达到）与重放失败回归。
      补勾依据：修复工作树 `ReplayWindowProbe` 两组 `before/after=1000/1000、4/4`、`probe_exit=0`，日志 `logs/green-replay-window-worktree.log` SHA-256 `545c17d0684b443754a8ff3145f49f066df0cc0c3362cef2a19c257d184cdd7d`；定向回归 `mvn -B -ntp -o -Dtest=AiChatResumeRaceTest,AiChatResumeEmitterCallbackTest,AiChatSendFailureResumeRaceTest,AiSseEventBufferReplayWindowTest,AiChatStreamTerminalGuaranteeTest,AiChatStreamLifecycleHeartbeatTest,AiChatStreamLifecycleTimeoutTest,AiChatServiceImplTest test` exit 0，67/0/0/0，日志 `logs/green-targeted-lifecycle-worktree.log` SHA-256 `1aab3f5d4851bdf0936be4764490d9740860a3250e6f3e2fd3716511ab29e9b2`；`mvn -B -ntp -o compile pmd:check` exit 0，日志 `logs/precommit-compile-pmd.log` SHA-256 `75f3c4e471b92556e0c77585f960c2cb2de842216050497a858c4d6334fb65d0`。
- [x] 复核 start/meta/sources/title 直写出入口：统一经 `AiChatStreamLifecycle.sendBufferedEvent` 守卫；起始写失败认领终态、保留 generation 终态重放索引、不启动模型；标题写失败认领终态并保留此前缓冲事件。新增服务回归覆盖四个出口，旧候选上新测试不可编译（新增缓冲接口），行为红绿由主审探针和旧候选对照留证。
      补勾依据：`AiChatServiceImplTest` 4 个新出口用例与 `AiChatSendFailureResumeRaceTest`、`AiSseEventBufferReplayWindowTest` 在定向回归 67/0/0/0 内通过（日志 SHA-256 同上）；旧候选 `74c4e3a8` 的 `ReplayWindowProbe` 红日志 SHA-256 `6517c3c9798731b62184b30bbb60e00dec44a3f71dd5a200e9183e25dc8bdfcd`。
- [x] 原心跳/正文探针与隔离 MySQL 8.0.36 + 127.0.0.1 回环模型替身真实 HTTP 验收（活跃/终态 Last-Event-ID、单次模型调用、中文正文与来源、私库有权/无权、缺部门旧账号、KB 关闭/MISS/FAILED）在修复工作树复跑通过，外部模型 opt-in 关闭。
      补勾依据：原心跳探针 `probe_result healthy_current=true failed_current=true failed_replaced=true`、原正文探针 `probe_result failed_current=true failed_replaced=true`（均 `probe_exit=0`），日志 `logs/green-heartbeat-resume-probe-worktree.log` SHA-256 `f75ec54f5b02fee60e691d55eaf7443ac49fce2610241899c809d84657a32e84`、`logs/green-buffered-send-resume-probe-worktree.log` SHA-256 `ad2c4c96beeb180390e534a53c79998dc4328de3e9dcb67dec11d46539b30a87`；验收 `mvn -B -ntp -o test-compile failsafe:integration-test failsafe:verify -Dit.test=ChatKnowledgeDeliverySseResumeRaceIT -Dsserace.evidence.dir=... -Dsserace.fixture=...` exit 0、1/0/0/0，日志 `logs/acceptance-worktree-it.log` SHA-256 `98a3fe7cba0a9e1ab7e628e5323219387f23105a656cd4250b28a19d48da84ae`、结果 JSON `evidence/acceptance-worktree/sse_resume_race_acceptance.json` SHA-256 `4862ac553eb2aac4c216048648603b858fdd113e1953fa1a511a7ed175603b35`（48/48 checks true）；临时验收 IT 留档 `archive/ChatKnowledgeDeliverySseResumeRaceIT.java` SHA-256 `bddfb378a2634cb43deace630653cf2528aed5a085c5dc85436a5872d909bad7`，已从源码树移除。最终 SHA 复跑与全量门禁见协作树交接。

## 任务组 9 · 补修：旧心跳迟到误提交新连接失败帧（sse-retired-heartbeat）

- [x] 复跑主审 `RetiredHeartbeatReplayWindowProbe` 并固化确定性回归：未改 `7f3db165` 上旧心跳失败后暂停、续传绑定新连接、新连接 delta 写失败暂存、放行旧心跳、当前连接认领终态并重放，条数 1000→999、容量 4→2（`probe_exit=1`）；旧心跳先处理对照组 `1000/1000、4/4`、`probe_exit=0`；三例新回归在旧代码上 3/3 失败。
      补勾依据：红灯日志 `work/evidence-fix-chat-knowledge-delivery-sse-retired-heartbeat/logs/red-retired-heartbeat-7f3db165.log` SHA-256 `f0a843eaa4e9a41c0d385080ea05cd4827174a19fa70fa9b217c232c48e0ac43`、`logs/red-send-failure-regression-7f3db165.log` SHA-256 `fc9bb8e3cc9e11223632131e1164671dfb85a56ab301febe887f029af1b679b0`；探针原文 `archive/RetiredHeartbeatReplayWindowProbe.java` SHA-256 `b3cc1dca0b3a7f0373e35a4da7cd1652eccb82d0684c9f3caa9cc48039695a60`。根因在 `AiChatSendFailureGuard.handle` 的 stale 分支提交新连接尚未送达的待判定帧，触发正常容量淘汰；当前连接随后移除自身失败帧，已交付历史无法恢复。
- [x] 最小修复：已被替换的 emitter stale 失败不再修改缓冲或流状态；只有当前连接可认领终态、移除自己的失败帧、释放订阅并仅清理一次；续传成功仍由 `AiChatSseEventWriter.resume` 提交失败帧。回归按同一 `Last-Event-ID` 比较条数与容量两组完整事件 ID/顺序，并验证重放失败不提交、不换连。
      补勾依据：修复工作树探针 `logs/green-retired-heartbeat-worktree.log` SHA-256 `0a3ff53dbfff5a000c691d7d9bef62e22db6c0673c2395bc96387cfa0f06c9be`（两组对照与重叠均 `1000/1000、4/4`，`probe_exit=0`）；`AiChatSendFailureResumeRaceTest` 12/12，新增三例覆盖条数/容量边界与重放失败，日志 `logs/green-send-failure-regression-worktree.log` SHA-256 `f36fd72422ca9e3adc935fe7e00f9d962bab617c317aa4c0d49a50abe35235ff`；定向生命周期回归 `mvn -B -ntp -o -Dtest=AiChatResumeRaceTest,AiChatResumeEmitterCallbackTest,AiChatSendFailureResumeRaceTest,AiSseEventBufferReplayWindowTest,AiChatStreamTerminalGuaranteeTest,AiChatStreamLifecycleHeartbeatTest,AiChatStreamLifecycleTimeoutTest,AiChatServiceImplTest test` exit 0，70/0/0/0，日志 `logs/green-targeted-lifecycle-worktree.log` SHA-256 `72e2ebe530fe43bb3016d4624b1e03fe5c51c8035f1e105a4c9df2db2aaf86de`。最终 SHA 的四探针、真实 HTTP 验收、门禁与冻结检查结果见协作树交接。
