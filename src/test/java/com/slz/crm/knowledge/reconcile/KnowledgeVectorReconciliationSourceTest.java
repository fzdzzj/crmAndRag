package com.slz.crm.knowledge.reconcile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.slz.crm.knowledge.vector.QdrantVectorStore;
import com.slz.crm.platform.audit.GovernanceAuditRecorder;
import com.slz.crm.platform.mapper.PlatformReconcileItemMapper;
import com.slz.crm.platform.mapper.PlatformReconcileReportMapper;
import com.slz.crm.platform.reconcile.ReconcileScanRequest;
import com.slz.crm.platform.reconcile.ReconcileScanResult;
import com.slz.crm.platform.reconcile.ReconciliationResource;
import com.slz.crm.platform.reconcile.ReconciliationService;
import com.slz.crm.server.mapper.DocumentVectorChunkMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

/** DB↔Qdrant 只读对账源单测：覆盖空/内存降级、正常列表映射及经 ReconciliationService 检出 MISSING/ORPHAN。 */
class KnowledgeVectorReconciliationSourceTest {

  @Test
  void mysqlSourceShouldReturnAuthoritativeDistinctDocumentIds() {
    DocumentVectorChunkMapper mapper = mock(DocumentVectorChunkMapper.class);
    when(mapper.selectDistinctActiveDocumentIds()).thenReturn(List.of("doc-1", " ", "doc-2"));

    MySqlDocumentReconciliationSource source = new MySqlDocumentReconciliationSource(mapper);

    assertThat(source.storageType()).isEqualTo("MYSQL");
    assertThat(source.authoritative()).isTrue();
    assertThat(source.listResources())
        .containsExactly(
            new ReconciliationResource("doc-1", ""), new ReconciliationResource("doc-2", ""));
  }

  @Test
  @SuppressWarnings("unchecked")
  void qdrantSourceShouldReturnEmptyWhenStoreAbsent() {
    ObjectProvider<QdrantVectorStore> provider = mock(ObjectProvider.class);
    when(provider.getIfAvailable()).thenReturn(null);

    QdrantVectorReconciliationSource source = new QdrantVectorReconciliationSource(provider);

    assertThat(source.storageType()).isEqualTo("QDRANT");
    assertThat(source.authoritative()).isFalse();
    assertThat(source.listResources()).isEmpty();
  }

  @Test
  @SuppressWarnings("unchecked")
  void reconcileServiceShouldDetectMissingAndOrphanDocuments() {
    DocumentVectorChunkMapper chunkMapper = mock(DocumentVectorChunkMapper.class);
    when(chunkMapper.selectDistinctActiveDocumentIds()).thenReturn(List.of("doc-both", "doc-db"));
    QdrantVectorStore qdrantStore = mock(QdrantVectorStore.class);
    when(qdrantStore.listAllDocumentIds()).thenReturn(Set.of("doc-both", "doc-qdrant-orphan"));
    ObjectProvider<QdrantVectorStore> provider = mock(ObjectProvider.class);
    when(provider.getIfAvailable()).thenReturn(qdrantStore);

    ReconciliationService service =
        new ReconciliationService(
            mock(PlatformReconcileReportMapper.class),
            mock(PlatformReconcileItemMapper.class),
            mock(GovernanceAuditRecorder.class),
            new SimpleMeterRegistry(),
            List.of(
                new MySqlDocumentReconciliationSource(chunkMapper),
                new QdrantVectorReconciliationSource(provider)));

    ReconcileScanResult result =
        service.scan(new ReconcileScanRequest("VECTOR_DRY_RUN", true, "user:1", 24));

    assertThat(result.report().getStatus()).isEqualTo("COMPLETED");
    assertThat(result.items())
        .extracting(item -> item.getResourceId() + ":" + item.getDiffType())
        .containsExactlyInAnyOrder("doc-db:MISSING", "doc-qdrant-orphan:ORPHAN");
  }
}
