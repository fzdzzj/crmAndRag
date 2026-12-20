package com.slz.crm.knowledge.reconcile;

import com.slz.crm.knowledge.vector.QdrantVectorStore;
import com.slz.crm.platform.reconcile.ReconciliationResource;
import com.slz.crm.platform.reconcile.ReconciliationSource;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Qdrant 向量集合对账源（从属数据源，只读）。
 *
 * <p>通过可选 {@link ObjectProvider} 获取 {@link QdrantVectorStore}：dev/test 内存模式下无 Qdrant bean 时安全返回空列表，
 * 不阻断启动；启用 Qdrant 时通过只读分页 {@code scrollAsync} 列出集合内全部 {@code documentId}，交由 {@code
 * ReconciliationService} 生成 dry-run 差异报告。
 */
@Component
public class QdrantVectorReconciliationSource implements ReconciliationSource {

  private final ObjectProvider<QdrantVectorStore> qdrantVectorStoreProvider;

  public QdrantVectorReconciliationSource(
      ObjectProvider<QdrantVectorStore> qdrantVectorStoreProvider) {
    this.qdrantVectorStoreProvider = qdrantVectorStoreProvider;
  }

  @Override
  public String storageType() {
    return "QDRANT";
  }

  @Override
  public boolean authoritative() {
    return false;
  }

  @Override
  public List<ReconciliationResource> listResources() {
    QdrantVectorStore store = qdrantVectorStoreProvider.getIfAvailable();
    List<ReconciliationResource> result = List.of();
    if (store != null) {
      Set<String> documentIds = store.listAllDocumentIds();
      if (documentIds != null && !documentIds.isEmpty()) {
        result =
            documentIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .map(id -> new ReconciliationResource(id, ""))
                .toList();
      }
    }
    return result;
  }
}
