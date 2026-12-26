# 任务清单 · 检索故障降级、FULLTEXT 同分确定性与 KBC-04 回归

<!-- id: cover-rag-retrieval-answer-regressions -->

## 任务组 1 · 基线、政策与输入

- [x] 核对两项前置卡已落地并从当前 master 开特征分支
      补勾依据（2026-12-26）：前置卡 `5370a15052d7f4c3a177ebe22ed2770579bfeca2` 经 Owner 授权以 `--no-ff` 合入本地 master，形成实际基线 `f2221f2ccda13dc436867307f9fdcfc7ee858559`；随后仅从该提交创建 `feature/cover-rag-retrieval-answer-regressions`，代码提交 `5f23a79e8d5a20a34e7d2e42192a1a2b55e75abb`、行号锚修正 `3ca69eb574567cdc15ee82800d5b1f474f2128e6`、基线提交 `57407771b33239faddefa9dce658838c80ba349b`。
- [x] 读取仓规、复核档位政策、迁移 runbook §6 与三份指定交接
      补勾依据：`docs/review-intensity-policy.md` 落档判据无 A 档要素（无迁移/权限语义/真外发/冻结契约变更），本卡判 **B 档**；本卡复用原合成夹具并锁定输入 `evaluation/questions.json` SHA-256 `01034450fee85f81db7b378b79cd91f1a14677534569682001d35e6bcd6c7e97`、`evaluation/answer_key.json` SHA-256 `6b35c5c4ace3b904b6e2ced0dc81cfebe27c148860dae81dd1bd35a8f8b7f81d`、上轮人工判定 `evaluation/adjudication.json` SHA-256 `bef0c11179a50f3edc0e88b252e59ae19465b4a358b97eb19906ec3215e4a969`。

## 任务组 2 · FULLTEXT 同分与反向入库

- [x] 在真实 MySQL 8.0.36 复现全 0 同分、截断前候选与反向入库
      补勾依据：实际基线真库运行 `logs/fulltext-baseline.log` SHA-256 `a5b8dea7ac77780f1565f2a75e0ba36e810711d3a36ca2b3f637d407188f1f8e`（exit 0）；原样全匹配 `evidence/fulltext_baseline/fulltext_all_matches.json` SHA-256 `63a86b87c3a1210e033a51a99b5d5331291d7e9f6d4faca7638bdfb0e8860afc`；反向库 `evidence/fulltext_baseline/tie_order_reverse_kb.json` SHA-256 `7d6a5253aecb1da72107a58228f91668e40eca8e77f739b987cf3964695097e5`；重算摘要 `evidence/fulltext_analysis.json` SHA-256 `c15f7505ae7736d038f14ce6d47f1d1ef4861127ea7eb094875921daf8a781a2`。
- [x] 定位全 0 根因并与相关性收益、tie-break 收益分账
      补勾依据：同库 46 行快照 `evidence/fulltext_postopt/fts_cache_probe.json` SHA-256 `d02150247ab91e4cbc2529980997111031a7a054a6b5ed251e889520c3c24d4a`（`OPTIMIZE` 前 46/46 matched 全 0；后 46/46 为正，0.013769…24.333824）；`logs/fulltext-postopt.log` SHA-256 `252f07badd5db60194f118a7fc599711a92be5c71807c041d43b9b7928f6bb37`（exit 0）；实现只加 `c.id ASC`，不声明相关性收益。

## 任务组 3 · 向量路故障注入与授权/类目

- [x] 通过真实聊天入口注入 embedding 失败与向量查询失败
      补勾依据：基线 `logs/chat-baseline-red.log` SHA-256 `591e46e17308e0b7ff6313e7c074503fef3f701d32ce22adb96f45b68cda1753`（exit 0）和 `evidence/chat_baseline_red/cover_rag_results.json` SHA-256 `cb8ee54ae612ab8fbba5bd0151fae6d9a628560175f004124860726a8e401463`（8/14 checks true：两类故障均 `FAILED`、0 源）；修复后 `logs/chat-green.log` SHA-256 `5b63c175db71b9507a1a89957abe2bf4dc01a8cc99a8ee17e07c20c549d42191`（exit 0）和 `evidence/chat_green/cover_rag_results.json` SHA-256 `e3612e79696e18accbad130a0d8d8a83d7dcb0350680b7fb14bff259442a4c7b`（14/14 checks true：两类故障 `HIT`、5 源进入模型；无稀疏候选时仍 `FAILED`；健康空结果仍 `MISS`）。
- [x] 覆盖授权库、类目过滤及确实存在私有候选的越权反例
      补勾依据：`evidence/chat_green/cover_rag_results.json` 中 `FAULT_EMBED_AUTHZ_POS` 返回公共+私有 2 源、`FAULT_EMBED_AUTHZ_NEG` 与 `FAULT_VECTOR_AUTHZ_NEG` 仅返回公共 1 源且无 `PRIVATE_ONLY_SENTINEL_7Q9X`；`category_filter_probe` 对授权/未授权私库类目分别 `HIT`/`FAILED` 且无私有片段；类别探针哈希同上；权限矩阵/接口契约无改动。

## 任务组 4 · KBC-04 失败样本固化

- [x] 确定性本地替身复核 KBC-04 失败样本与断言
      补勾依据：锁定回放 `evaluation/kbc04_failure_replay.json` SHA-256 `3f40a73777eacb9850218a59236de1ec0d273a796be37202f3a2667b482ac21f`；`evidence/chat_green/cover_rag_results.json` 中 T1 Q01 SSE 含 `[3]` 而落库/引用为 `[2]`、Q05 自相矛盾无 117 分支、Q06 把 9202 写成 9204 并断言状态 2，四项固定断言皆 true；三题回放均规则/正反例进入模型并 `HIT`。
- [x] 逐题核对条款召回、实体串用、引用支撑与有权限 CRM 状态
      补勾依据：`evidence/kbc04_readjudication.json` SHA-256 `538e54726e16a79d1f9ce7cbc2f7bd6780368870b390b4b4d4288ad21efd5f67`（12 行：T0 0 对/4 部分/2 错，T1 2 对/1 部分/3 错；12/12 规则核心召回、仅 T1 Q06 实体串用、仅 T1 Q01 引用不一致）；本轮真实 HTTP/DB 权限与状态 `evidence/chat_green/crm_ground_truth.json` SHA-256 `a94a64fe943dccc907bc3d893889467a60f3d21208818fe40c474b58643667c4`（U_POS=111+117、U_NEG=仅111；9201/9202 状态 2 且持久化 9301/20241/9501、9302/20242/9502；9203 状态 1；两次重试无新增行）；真实 7B 原答案只读映射 `evidence/prior_real_model_answers_T0_T1.json` SHA-256 `c1574bb5ceb26f313223faca0789b994a13c5e905b34efdd4f6aab60e47c404c`。
- [x] 保留未收敛现象失败判据，KBC-04 继续暂停推广
      补勾依据：SSE `[3]`→历史 `[2]`、Q05/Q06 模型答案断言在三项失败判据中保留，未修改模型/提示/问题/答案键/评分；确定性替身不记作真实模型复测，真实模型质量仅沿用上轮锁定实测。

## 任务组 5 · 最小修复、门禁与交付

- [x] 先红后绿固化可收敛缺陷
      补勾依据：修复前 `logs/red-retrieval-fallback-unit.log` SHA-256 `0ee80a3270aabba0412e57a37cd1e38e347f81fbb050c59f84a849e4b8e99b85`（exit 1，2 errors）与 `logs/red-tiebreak-it.log` SHA-256 `b5a7fb2122bdcc43eb78bb26961a6360eba9a76353b80d9cca04f61a0f707f18`（exit 1，1 failure，实际 `[900,899,898,897,896]`）；修复后 `logs/green-retrieval-fallback-unit.log` SHA-256 `9412b7b65c15ddcc9a264c6b6e84b0c06cad06703b680f105a88962ec194a730`（exit 0，7/0/0/0）、`logs/green-unit-and-anchor.log` SHA-256 `e5d4ad67fda37f41f445b88280c58cb917a40d4bfdfb651813c9606ba6bab407`（exit 0，含 NearDup 锚 1/0/0/0）、`logs/green-tiebreak-it.log` SHA-256 `88131a25c9667b58c949bf349e1be3b96f94f37575e94e3062d237c1f07e263d`（exit 0，5/0/0/0）。
- [x] 跑静态门禁、干净全量 verify 并刷新回归基线
      补勾依据：`logs/targeted-static-checks.log` SHA-256 `64adf1d83a21b89c845ab65674ac1f62a003ac5004b2a1b5d06d42f60752eaec`（exit 0）；`logs/full-clean-verify.log` SHA-256 `6ec755ac9f31d5c7a58208c259c15912a8c747b6739635a3d44327afd584d36f`（exit 0，15:19，surefire 2314/0/0/1、failsafe 163/0/0/18）；`logs/baseline-update.log` SHA-256 `44dcd1513328a3973f691a89b5a963fe8ba8cf8211acb45ee04889881f99a260`（exit 0）、`logs/baseline-check-after-update.log` SHA-256 `c71ea37ee65e474655198772034b6c7d09928c860d55b12b238a1c47088a144c`（exit 0）；基线 `scripts/test-baseline.txt` 的 `source-revision=3ca69eb5`、`surefire.tests=2314`、`failsafe.tests=163`。
- [x] 最终全量 merge-gate 与双树核对、交接清单落盘
      补勾依据：`logs/merge-gate-with-verify.log` SHA-256 `02777da72ce0d78fbd06d4027860999e957549a623264a4f4b2e17a7ebe1fa4d`（exit 0，11/11 子门禁 PASS：unit/checkstyle/spotbugs/spotless/pmd/it/baseline/frontend-unit/hook/bijection/pmd-baseline）；代码提交 `5f23a79e8d5a20a34e7d2e42192a1a2b55e75abb`、`3ca69eb574567cdc15ee82800d5b1f474f2128e6`，基线提交 `57407771b33239faddefa9dce658838c80ba349b`；协作树交接 `work/handoff-cover-rag-retrieval-answer-regressions.md` 与证据根 `work/evidence-cover-rag-retrieval-answer-regressions/` 保留全部未测边界，权威树最终仅 feature 分支提交、未 merge/push。

## 任务组 6 · 独立复核 D1 补修（B 档）

- [x] 旧 SHA 先红、新 SHA 转绿并提交最小补修
      补勾依据（2026-12-26）：复用复核夹具的 `RetrievalCompositeFaultIsolationTest`（13 例：RRF/weighted 各覆健康命中、健康空、首路 embedding/向量查询一次性失败、故障无候选，另含 RRF 全文命中保留后续向量独有条款）在旧 SHA `6b48c7e2510d5be5c8d04a3d8a7e7d0cfb31a999` 实跑 `mvn -B -ntp -o -Dtest=RetrievalCompositeFaultIsolationTest test`：`work/evidence-cover-rag-retrieval-answer-regressions-followup/logs/red-composite-fault-isolation.log` SHA-256 `13511602fee32122e7e73543ada2e095b079d8a38b0e49228446a821ba81fac0`（exit 1，13/5/4/0；4 个单次故障 HIT 用例抛错、全文命中场景缺后续向量条款、故障无候选搜索数与实际调用不符）。修复提交 `0125396ef3125a804e1243da5084b6c594b199e7`：`RetrievalRouteFaultGuard#forSubquery` 隔离每个子查询的“是否跳过向量查询”，父守卫只汇总曾失败；新 SHA 定向单测 `mvn -B -ntp -o -Dtest=RetrievalCompositeFaultIsolationTest,SparseRecallPipelineTest,ConstraintQuerySplitterTest,NearDupFusionImpactDecisionTest,NearDupFusionImpactGuardTest test`：`.../logs/green-targeted-unit.log` SHA-256 `80a02f4e0a3e8574a51a279d0c6c6f4cb05487a3512de09b4387f46941585936`（exit 0，36/0/0/0，其中新类 13/13、质量锚 1+9 绿）。
- [x] 复跑隔离 MySQL + 回环替身验收、全量 verify 与测试基线
      补勾依据：临时复用既有 `CoverRagRetrievalAnswerIT`（真实隔离 MySQL/Flyway/HTTP 入口 + 127.0.0.1 确定性 OpenAI-compatible 回环替身）`mvn -B -ntp -o failsafe:integration-test failsafe:verify -Dit.test=CoverRagRetrievalAnswerIT -Dpilot.evidence.dir=...followup/evidence/chat_followup -Dpilot.fixture.dir=.../fixtures/kbc04 -Dpilot.questions=.../evaluation/questions.json -Dpilot.replay.file=.../evaluation/kbc04_failure_replay.json -Dpilot.baseline.sha=f2221f2ccda13dc436867307f9fdcfc7ee858559 -Dpilot.branch=feature/cover-rag-retrieval-answer-regressions`：`.../logs/verify-chat-followup.log` SHA-256 `123ee3371e3581923ae8766aa36cbfcbff69c95744a8e917f87c10695579c91e`（exit 0，1/0/0/0）；`.../evidence/chat_followup/cover_rag_results.json` SHA-256 `cc153aa19315d224c2442a9d697d8501cba5392a1f4d5c4ae6463fa59b6722ad`（14/14 checks true，`model_mode=loopback-deterministic-openai-compatible-stub`、`model_real_quality_remeasured=false`，测试夹具运行后已删除）。`mvn -B -ntp -o clean verify`：`.../logs/full-clean-verify.log` SHA-256 `480b2ec5107be41bf828a1a9e1a3ea0f77e5e7a61ba1812c6d34ba569139aba5`（exit 0，surefire 2327/0/0/1、failsafe 163/0/0/18）；`bash scripts/check-test-baseline.sh --update`：`.../logs/baseline-update.log` SHA-256 `a15ae9c36ae11b171ea714cfc6e536652cf7b4d03b39cb43730d75af84b46e52`（exit 0，source-revision=0125396e，surefire reports=377/tests=2327/skipped=1，failsafe reports=53/tests=163/skipped=18），基线提交 `721bf18921b21dd0ababa0c1487c2f6e555d4198`；随后 `bash scripts/check-test-baseline.sh`：`.../logs/baseline-check-before-commit.log` SHA-256 `f04bde845fdd49a424d84ed18057f2b7284f22e2a06ea7adf5283f488abfb360`（exit 0）。
- [x] merge-gate --with-verify 与双树机械核对、交接落盘
      补勾依据（2026-12-26）：HEAD `721bf18921b21dd0ababa0c1487c2f6e555d4198` 上 `bash scripts/merge-gate.sh --with-verify`：`.../logs/merge-gate-with-verify.log` SHA-256 `c0df85d17d257499945696b655f850384a961af22aa3dba60a42b664c262367f`（exit 0，11/11 子门禁 PASS：unit/checkstyle/spotbugs/spotless/pmd/it/baseline/frontend-unit/hook/bijection/pmd-baseline）；双树机械核对 `D:/git/Git/bin/bash.exe scripts/tests/review-mechanical-check.sh --master-tree ../crmAndRag --tasks openspec/changes/cover-rag-retrieval-answer-regressions/tasks.md` exit 0（最终 HEAD 与日志/哈希见交接报告）；交接 `work/handoff-cover-rag-retrieval-answer-regressions-followup.md`，新证据根 `work/evidence-cover-rag-retrieval-answer-regressions-followup/`；旧报告/证据保留未改，代码提交止于本地 feature 分支、未 merge/push，KBC-04 继续暂停推广。
