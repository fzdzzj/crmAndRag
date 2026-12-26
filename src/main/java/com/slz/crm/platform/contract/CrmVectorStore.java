package com.slz.crm.platform.contract;

import java.util.List;

/**
 * 平台级向量库抽象：保留 {@code documentId/chunkIndex/pageNo} 等业务锚点元数据，支持生产 Qdrant 与本地/测试内存双实现。
 *
 * <p>实现须支持并发读写；Qdrant 不可达时由上层决定降级，不在此静默吞错。
 */
public interface CrmVectorStore {

  /**
   * 写入或覆盖一条向量。
   *
   * @param record 向量记录（id 唯一；重复 id 视为覆盖）
   */
  void upsert(VectorRecord record);

  /**
   * 批量写入（文档入库的常规路径，实现应尽量复用连接）。
   *
   * @param records 向量记录集合；空集合为合法调用（直接返回）
   */
  void upsertAll(List<VectorRecord> records);

  /**
   * 相似度检索。
   *
   * @param request 查询向量 + topK + 元数据过滤
   * @return 按 score 降序的命中列表；无命中返回空列表（不返回 null）
   */
  List<VectorSearchHit> search(VectorSearchRequest request);

  /**
   * 按文档删除全部切片向量（文档重传/删除时用）。
   *
   * @param documentId 文档主键
   */
  void deleteByDocumentId(String documentId);
}
