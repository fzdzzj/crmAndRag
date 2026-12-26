# 检索向量路故障降级、FULLTEXT 同分确定性与 KBC-04 回归

<!-- id: cover-rag-retrieval-answer-regressions -->
<!-- tier: B -->

## 背景

真实聊天入口的混合检索在查询 embedding 或向量查询失败时，会在进入
`SparseRecallService` 之前中止，导致仍可命中的 MySQL FULLTEXT 候选没有进入模型。与此同时，
FULLTEXT 在全 0 同分下只有 `ORDER BY score DESC`，截断结果依赖 InnoDB 自然返回顺序。
KBC-04 的上一轮真实 7B 实测还留下示例实体串用、未知状态直接断言，以及 SSE 引用与历史引用不一致的失败样本。

## 变更

- `DocumentVectorChunkMapper#fulltextSearch` 增加 `c.id ASC` 次级键，保障同一数据快照下的同分排序可重复；
  不改评分公式、相关度阈值、授权库 JOIN、类目过滤或 `LIMIT` 语义。
- 新增 `RetrievalRouteFaultGuard`：查询 embedding 失败时跳过向量路，向量查询抛错时降级该路并继续稀疏路；
  融合后若仍无候选且向量路曾失败，抛错交给 AI 编排标记 `FAILED`，不把故障误报成正常 `MISS`。
  稀疏路继续接收原有授权 KB 集合与类目，授权与类目过滤语义不变。
- 新增/加强定向回归：故障降级命中、故障且无候选的失败语义、健康空结果、授权/类目参数传递；
  真实 MySQL 8.0.36 的全 0 同分、逆序主键写入、截断前后排序与 12 次重复读取一致性。
- 仅留证、不改模型/题目/规则/评分：确定性本机回环替身复核 KBC-04 链路、断言与失败样本；
  MySQL FTS index cache 刷盘前后的相关度差异另行评估，不把刷盘实验当作产品修复或 tie-break 收益。

## 非目标

- 不改冻结契约、SSE 事件字段/顺序、迁移、权限矩阵、依赖、模型、提示词、规则/案例文档或评分口径。
- 不宣称真实模型答题质量已修复；真实 7B 实测沿用并复核上一轮锁定快照，本轮未重跑真实模型。
- 不修 FULLTEXT 0 分本身与 SSE/历史引用号不一致；保留可复跑证据与失败判据，KBC-04 继续暂停推广。
- 不合并、不 push；由 Owner 另行授权合并和推送。
