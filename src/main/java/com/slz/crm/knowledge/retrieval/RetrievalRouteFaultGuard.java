package com.slz.crm.knowledge.retrieval;

import com.slz.crm.knowledge.embedding.EmbeddingService;
import java.util.List;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 文本检索的向量路故障守卫：embedding 或向量查询失败时只降级该路，稀疏路仍继续并保留授权/类目参数；最终两路都无候选时显式失败， 不再让 AI 编排把本轮误判为正常零命中。 */
final class RetrievalRouteFaultGuard {
  private static final Logger LOG = LoggerFactory.getLogger(RetrievalRouteFaultGuard.class);

  private final RetrievalRouteFaultGuard parent;
  private boolean vectorRouteFailed;

  RetrievalRouteFaultGuard() {
    this(null);
  }

  private RetrievalRouteFaultGuard(RetrievalRouteFaultGuard parent) {
    this.parent = parent;
  }

  /** 为当前子查询创建独立守卫，只把“曾失败”汇总给父守卫。 */
  RetrievalRouteFaultGuard forSubquery() {
    return new RetrievalRouteFaultGuard(this);
  }

  private void markVectorRouteFailed() {
    vectorRouteFailed = true;
    if (parent != null) {
      parent.markVectorRouteFailed();
    }
  }

  @SuppressWarnings("PMD.AvoidCatchingGenericException") // embedding 外呼故障边界：仅标记并降级，不能中断稀疏路
  float[] embed(EmbeddingService embeddingService, String query) {
    float[] result = null;
    try {
      result = embeddingService.embed(query);
    } catch (RuntimeException exception) {
      markVectorRouteFailed();
      LOG.warn("查询嵌入失败，稀疏路仍继续执行（不把故障当零命中）", exception);
    }
    return result;
  }

  @SuppressWarnings("PMD.AvoidCatchingGenericException") // 向量查询外呼故障边界：仅降级该路，不吞稀疏路可用候选
  List<RetrievalCandidate> vectorRecall(Supplier<List<RetrievalCandidate>> recall) {
    List<RetrievalCandidate> result = List.of();
    if (!vectorRouteFailed) {
      try {
        result = recall.get();
      } catch (RuntimeException exception) {
        markVectorRouteFailed();
        LOG.warn("向量检索失败，按空向量路降级并继续稀疏路", exception);
      }
    }
    return result;
  }

  List<RetrievalCandidate> rejectEmptyOnFailure(List<RetrievalCandidate> fusedCandidates) {
    if (vectorRouteFailed && (fusedCandidates == null || fusedCandidates.isEmpty())) {
      throw new IllegalStateException("向量检索失败，且稀疏路未取得可用候选");
    }
    return fusedCandidates;
  }
}
