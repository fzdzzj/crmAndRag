package com.slz.crm.knowledge.reconcile;

import com.slz.crm.platform.reconcile.ReconciliationResource;
import com.slz.crm.platform.reconcile.ReconciliationSource;
import com.slz.crm.server.mapper.DocumentVectorChunkMapper;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * MySQL 切片快照表对账源（权威主数据源，只读）。
 *
 * <p>仅查询未软删切片的去重 {@code document_id}，交由 {@code ReconciliationService} 与 Qdrant 对账源比对出 {@code
 * MISSING}/{@code ORPHAN} 差异，绝不自动删除数据。
 */
@Component
public class MySqlDocumentReconciliationSource implements ReconciliationSource {

  private final DocumentVectorChunkMapper chunkMapper;

  public MySqlDocumentReconciliationSource(DocumentVectorChunkMapper chunkMapper) {
    this.chunkMapper = chunkMapper;
  }

  @Override
  public String storageType() {
    return "MYSQL";
  }

  @Override
  public boolean authoritative() {
    return true;
  }

  @Override
  public List<ReconciliationResource> listResources() {
    List<String> documentIds = chunkMapper.selectDistinctActiveDocumentIds();
    List<ReconciliationResource> result = List.of();
    if (documentIds != null && !documentIds.isEmpty()) {
      result =
          documentIds.stream()
              .filter(id -> id != null && !id.isBlank())
              .map(id -> new ReconciliationResource(id, ""))
              .toList();
    }
    return result;
  }
}
