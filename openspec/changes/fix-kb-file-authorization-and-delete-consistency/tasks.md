# 任务清单 · 知识库文件授权与删除一致性修复 (fix-kb-file-authorization-and-delete-consistency)

<!-- id: fix-kb-file-authorization-and-delete-consistency -->
<!-- verify: bash scripts/merge-gate.sh --with-verify -->

## 任务组 1 · 基线、契约与红复现

- [x] 1.1 读取两树 `AGENTS.md`、`docs/review-intensity-policy.md`、`docs/migration-runbook.md` §6、冻结契约、评审/线索试点交接；从权威树干净 `master` 检出 `feature/fix-kb-file-authorization-and-delete-consistency`，记录实际基线与参考节点核对。
      补勾依据（2026-12-26 执行）：开工权威树 `git status --porcelain` 0 行、`master` HEAD=`1aba464ba295f4a9d86ca34c750db4984f00e065`，`git merge-base --is-ancestor 1aba464b HEAD` exit 0；`git checkout -b feature/fix-kb-file-authorization-and-delete-consistency 1aba464ba295f4a9d86ca34c750db4984f00e065` 后分支 HEAD 同 SHA。证据日志 `work/evidence-fix-kb-file-authorization-and-delete-consistency/logs/git-baseline-and-branch.txt` SHA-256 `c483802e538a90f6a153bcd18adab51c0151f5e14540d051328716a8d695b304`。
- [x] 1.2 编写隔离 MySQL 8.0.36 + 随机端口真实 HTTP + 只监听 127.0.0.1 的 embedding 替身验收 IT；在未修改生产代码的基线 1aba464b 跑红，覆盖授权矩阵、拒绝无副作用、删除后元数据仍活跃与并发/故障场景。
      补勾依据（2026-12-26 执行）：`bash scripts/run-acceptance-it.sh baseline-final it-baseline-final-red.log`（脚本最终归档 `work/evidence-fix-kb-file-authorization-and-delete-consistency/scripts/run-acceptance-it.sh` SHA-256 `32437f57e12234832327e35f40fe4525363a1a49c567f130ff08b72f7f46c904`）exit 1；94 项检查中 35 项失败（`all_checks_true=false`），日志 `logs/it-baseline-final-red.log` SHA-256 `dbb86482ba627b3cf735cb0578af6e6e62f258b3e2899df98bc1615ebb535ab6`、退出码文件 `logs/it-baseline-final-red.log.exit` SHA-256 `4355a46b19d348dc2f57c046f8ef63d4538ebb936000f3c9ee954a27460dd865`、结果 JSON `evidence/baseline-final/kb_file_auth_delete_acceptance.json` SHA-256 `7b76e0b5fd653aa7486af0115621a354b8fb5b34bb820029074173a0b8141eba`。

## 任务组 2 · 授权与删除一致性最小修复

- [x] 2.1 在服务层为 `GET /knowledge/files/{id}` 补所属库 `canRead`、为 `DELETE /knowledge/files/{id}` 补所属库 `canWrite`，保留端点全局 900 与既有 `Result<Boolean>`/缺失返回契约；拒绝路径无任何文件/切片/向量写入。
      补勾依据（2026-12-26 执行）：`KnowledgeFileDeletionSupport.java:33-81`（`readAuthorizedFile`/`deleteAuthorizedFile`）、`KnowledgeAdminService.java:216,231` 委托；定向单测 `mvn -B -ntp test -Dtest=KnowledgeAdminServiceTest` exit 0，`Tests run: 25, Failures: 0, Errors: 0, Skipped: 0`，日志 `logs/unit-knowledge-admin-final.log` SHA-256 `8cfed7eea65a38f1683b4dca5047d5c7f3b79193191520beafcc320c8e967e90`；IT 矩阵覆盖持 900 非成员私库/READER/PUBLIC 只读/EDITOR/Owner/成员 OWNER/缺 900 及拒绝前后快照一致（见 1.2 与 2.2 日志）。
- [x] 2.2 修复 `updateById` 不写 `@TableLogic is_deleted`：新增按 `document_id` 显式墓碑 UPDATE 与包含已删行查询，先持久化删除再按既有 documentId 链清向量/图片资产/切片；失败后同一 DELETE 入口可幂等复跑且只清该文档；检索向量命中按活动切片+活动文档二次过滤，覆盖向量删除失败与同文档在途重建回写。
      补勾依据（2026-12-26 执行）：`UploadedFileMapper.java:16,26`、`DocumentVectorChunkMapper.java:63,82`、`KnowledgeFileDeletionSupport.java:71-104`、`ChunkBackedHitFilter.java:19`、`KnowledgeRetrievalServiceImpl.java:457,518`。修后定向真库真实 HTTP：`bash scripts/run-acceptance-it.sh postfix-final2 it-postfix-final2.log` exit 0，94/94 checks true；日志 `logs/it-postfix-final2.log` SHA-256 `d46afbba7d04e9d5b728a2e8d96f556ffd876a47166247dc9c2f289bf629b99a`、退出码 `logs/it-postfix-final2.log.exit` SHA-256 `9a271f2a916b0b6ee6cecb2426f0b3206ef074578be55d9bc94f6f3fe3ab86aa`、结果 `evidence/postfix-final2/kb_file_auth_delete_acceptance.json` SHA-256 `8a2a9918b5fffb37154ecadf60d262d1b65113f0ee6271169c3bbe684d8ed39f`。修前/后 SQL 与状态摘录 `evidence/sql-delete-evidence.md` SHA-256 `97440c1e1db5a7833d0b7b1a00b715e0608aa2711b53c4bf6adf92c69a3930b6`。

## 任务组 3 · A 档门禁、基线与证据

- [x] 3.1 核对 embedding 等后台调用生效地址：隔离验收中所有模型出站只命中回环 127.0.0.1 替身，记录请求路径与属性键；记录 `platform.ai.model.base-url` 与 native embedding 的 `spring.ai.dashscope.embedding.base-url`/`spring.ai.dashscope.base-url` 分工作为独立发现。
      补勾依据（2026-12-26 执行）：`evidence/postfix-final2/kb_file_auth_delete_acceptance.json` 的 `details.stub_call_count=5`、`details.stub_loopback_only=true`、`stub_paths=["/api/v1/services/embeddings/text-embedding/text-embedding"]`；日志 `logs/it-postfix-final2.log` SHA-256 `d46afbba7d04e9d5b728a2e8d96f556ffd876a47166247dc9c2f289bf629b99a`；生效地址/键说明见交接 §5。
- [x] 3.2 按 A 档全量运行 `bash scripts/merge-gate.sh --with-verify`（含 checkstyle/spotbugs/spotless/pmd/it/frontend-unit/双射等），全绿留档；中间修前 PMD 3 项超标与行号锚漂移两轮失败日志保留并说明。
      补勾依据（2026-12-26 执行）：最终门禁日志 `logs/merge-gate-with-verify.log` SHA-256 `fd7423f0d432f7b99ed99867d203a2f716f3bcaf102c4084de0b4484e83422ee`、退出码 `logs/merge-gate-with-verify.exit` SHA-256 `9a271f2a916b0b6ee6cecb2426f0b3206ef074578be55d9bc94f6f3fe3ab86aa`（0），11/11 子门 PASS，[unit] 2309/0/0/1、[it] 162/0/0/18；门禁内验收 IT 结果 `evidence/postfix-gate-run/kb_file_auth_delete_acceptance.json` SHA-256 `764bb14b9546f001d2a817267778b309fb10c7f111cf456cc66c02ee5bd1e1e3`（94/94 true）。两轮中间失败：`logs/merge-gate-with-verify-first-pmd-fail.log` SHA-256 `ceab4e7ec2fe23316e0398919e317346448d9b5c5e72d4f0d491eb3f7071f168`、`logs/merge-gate-with-verify-second-anchor-fail.log` SHA-256 `0758032a5ae23643e46e085e09f072c17de0a9e8f4d47a84893a3d06333035e2`；锚回归定向复跑 `logs/targeted-unit-anchors-final.log` SHA-256 `869e5e9ec8516ac2862e830f4bf2a35d5b866662acac01cded66f55e46ea9814`（35/0/0/0）。
- [x] 3.3 以真实门禁运行结果执行 `bash scripts/check-test-baseline.sh --update` 并复核，基线数字只由脚本写入。
      补勾依据（2026-12-26 执行）：`logs/baseline-update.log` SHA-256 `ba66738f40228c57cb4ee5c02031cd076933a50221d4d4979f971cfb22c36863`、`logs/baseline-update.exit` SHA-256 `9a271f2a916b0b6ee6cecb2426f0b3206ef074578be55d9bc94f6f3fe3ab86aa`（0）；`bash scripts/check-test-baseline.sh` exit 0，`logs/baseline-check-after-update.log` SHA-256 `f726fdf02d0e9936379047bff03c85f314faa683ca4af25bc11a65588fc9754d`；写入后 `scripts/test-baseline.txt` SHA-256 `8a14d4092be2e2be1487ccf54d316df962e5c672f19e3325d035cbc997b4231f`（surefire 376/2309/1；failsafe 53/162/18；source-revision=79da8443 净树）。

## 任务组 4 · 交付与交接

- [x] 4.1 产出协作树 `work/handoff-fix-kb-file-authorization-and-delete-consistency.md`（含基线/最终 SHA、file:line、SQL 与故障注入证据、退出码、跳过原因、日志哈希、相邻策略/sync 单列、未 merge/push），在 feature 分支提交代码与 OpenSpec/基线，不执行 merge/push。
      补勾依据（2026-12-26 执行）：分支 `feature/fix-kb-file-authorization-and-delete-consistency`，代码提交 `79da84433e03ecf84033bd6cf94de65bc8a6c1e8`；交接 `D:/code/crmAndRag/work/handoff-fix-kb-file-authorization-and-delete-consistency.md` 与证据目录 `D:/code/crmAndRag/work/evidence-fix-kb-file-authorization-and-delete-consistency/`（`SHA256SUMS.txt` 实算清单）；双树机械核对日志 `logs/mechanical-check.log` 及最终提交 SHA 见交接 §8/§9（`git status --porcelain` 权威树 0 行）。
