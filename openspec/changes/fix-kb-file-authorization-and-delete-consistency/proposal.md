# 提案 · 知识库文件详情/删除授权与删除一致性修复

> 档位：**A 档**（权限语义变更 + 知识库删除一致性；不新增 DB 迁移、不改冻结契约/OpenAPI）
> 分支：`feature/fix-kb-file-authorization-and-delete-consistency`
> 实际基线：权威树 `master` 干净检出 `1aba464ba295f4a9d86ca34c750db4984f00e065`
> 来源：协作树 `work/handoff-knowledge-iteration-cases-pilot-review.md` KBC-05 / D10（900 只做功能权限、文件详情/删除未按目标库复核），以及 `work/handoff-knowledge-lead-conversion-case-pilot.md` §3（DELETE 返回成功但 `uploaded_file.is_deleted` 仍为 0）

## 1. 背景与目标

1. **两层鉴权闭合**：`GET /knowledge/files/{id}` 保留全局 `@RequirePermission(KNOWLEDGE_ADMIN_MANAGE=900)`，服务层补文件所属知识库 `canRead`；`DELETE /knowledge/files/{id}` 保留 900，服务层补目标库 `canWrite`。拒绝写入时文件/切片/向量点位零变化；缺 900 仍由拦截器先拒。
2. **删除一致性**：修复 `updateById` 跳过 `@TableLogic is_deleted` 导致 DELETE 成功但元数据仍活跃；以显式 `UPDATE uploaded_file SET is_deleted=1 WHERE document_id=? AND is_deleted=0` 先持久化墓碑标记，再按既有 `documentId` 链路清理向量、图片资产/图片向量、切片行。清理失败时标记不回滚，重试同一 DELETE 可幂等复跑且只按该 `documentId` 清理。
3. **残留不可见**：向量删除失败或同文档在途重建/重建回写时，详情、列表、稀疏召回、向量召回均不返回已删内容；检索侧按命中切片主键二次校验其切片与所属文档仍有效。

## 2. 非目标与外部发现（单列，不随本卡修改）

- 检索策略端点（`GET/PUT/DELETE /knowledge/strategies...`、rollback）仍仅挂 900、不按 `kbId` 复核 `canRead/canWrite`；全量 sync（`POST /knowledge/admin/sync/{entity}`、`/admin/sync/all`）仍仅挂 900、无库级范围且可能外呼嵌入/写向量；均已单列证据并留待另卡定夺。
- 不改迁移脚本/表结构、不改 `frontend/openapi.yaml`、不改冻结契约、不改前端。
- 不执行 merge/push；由 Owner 授权。
- 不调用真实 DashScope/Qdrant/MinIO；验收全部使用隔离 MySQL 8.0.36 + 只监听 `127.0.0.1` 的 embedding 替身 + in-memory 向量/存储，并记录生效地址。

## 3. 验收

- 隔离 MySQL + 真实 HTTP：授权矩阵（900 非成员私库、READER、PUBLIC 只读、EDITOR/OWNER/成员 OWNER、缺 900、已删文件/已删库残留）、拒绝无副作用、首删/重复删/已删文件契约；
- 修前红（基线 SQL/受影响行数/前后状态）→ 修后绿；注入向量删除失败后持久标记可见性、复跑清理不误清其他文档；同文档在途重建竞态不重新可见且复跑可清残留；
- embedding 等后台调用仅命中回环替身，记录生效地址与属性键；
- 按 A 档运行定向红绿、`bash scripts/merge-gate.sh --with-verify`，双树机械核对，OpenSpec 逐项留命令与 SHA-256；仅在 feature 分支提交。
