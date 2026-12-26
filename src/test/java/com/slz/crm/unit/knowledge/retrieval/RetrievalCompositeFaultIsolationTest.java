package com.slz.crm.unit.knowledge.retrieval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.slz.crm.common.enumeration.DataScopeLevel;
import com.slz.crm.knowledge.auth.KnowledgeBaseAuthorizationService;
import com.slz.crm.knowledge.embedding.EmbeddingService;
import com.slz.crm.knowledge.retrieval.Bm25Scorer;
import com.slz.crm.knowledge.retrieval.ConstraintQuerySplitter;
import com.slz.crm.knowledge.retrieval.DefaultWeightedReranker;
import com.slz.crm.knowledge.retrieval.KnowledgeRetrievalServiceImpl;
import com.slz.crm.knowledge.retrieval.RetrievalCandidate;
import com.slz.crm.knowledge.retrieval.RetrievalQueryRewriteService;
import com.slz.crm.knowledge.retrieval.RrfFusion;
import com.slz.crm.knowledge.retrieval.SparseRecallService;
import com.slz.crm.knowledge.vector.InMemoryVectorStore;
import com.slz.crm.platform.contract.CrmVectorStore;
import com.slz.crm.platform.contract.DynamicConfigService;
import com.slz.crm.platform.contract.ModelProvider;
import com.slz.crm.platform.contract.UserContext;
import com.slz.crm.platform.contract.UserContextHolder;
import com.slz.crm.platform.contract.VectorRecord;
import com.slz.crm.platform.contract.VectorSearchHit;
import com.slz.crm.platform.contract.VectorSearchRequest;
import com.slz.crm.server.ai.port.KnowledgeRetrievalPort;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;

/**
 * D1 回归：复合查询的向量故障守卫必须按子查询隔离，“是否跳过向量查询”只属于当前子查询， 同时汇总任一路曾失败的信息以区分 HIT / FAILED / 健康 MISS。
 *
 * <p>夹具复用协作树复核反例：Mockito embedding 替身 + InMemoryVectorStore 记录器，不访问网络/真库。
 */
@ExtendWith(MockitoExtension.class)
class RetrievalCompositeFaultIsolationTest {
  private static final long KB_ID = 1L;
  private static final String QUERY = "客户主体变更且重新签合同要满足条件";
  private static final String LEFT = "客户主体变更";
  private static final String RIGHT = "重新签合同要满足条件";
  private static final String UNIQUE_CLAUSE = "客户主体变更唯一正确条款：重新签合同需重签";
  private static final String UNAUTHORIZED_CLAUSE = "未授权知识库私有条款";
  private static final String WRONG_CATEGORY_CLAUSE = "错误类目条款";
  private static final String SPARSE_CLAUSE = "全文命中条款：AX-9 备件统一放在 C-07 库位";

  @Mock private KnowledgeBaseAuthorizationService authorizationService;
  @Mock private EmbeddingService embeddingService;
  @Mock private ModelProvider modelProvider;
  @Mock private ObjectProvider<DynamicConfigService> dynamicConfigProvider;
  @Mock private DynamicConfigService dynamicConfigService;
  @Mock private SparseRecallService sparseRecallService;

  private RecordingVectorStore vectorStore;
  private UserContext user;

  @BeforeEach
  void setUp() {
    user = new UserContext(1L, 2L, 10L, DataScopeLevel.SELF, "user");
    UserContextHolder.set(user);
    vectorStore = new RecordingVectorStore();
    vectorStore.seed(
        "good", "doc-good", "55", UNIQUE_CLAUSE, new float[] {1f, 0f}, "1", "contract");
    vectorStore.seed(
        "unauthorized",
        "doc-unauthorized",
        "66",
        UNAUTHORIZED_CLAUSE,
        new float[] {1f, 0f},
        "2",
        "contract");
    vectorStore.seed(
        "wrong-category",
        "doc-wrong-category",
        "77",
        WRONG_CATEGORY_CLAUSE,
        new float[] {1f, 0f},
        "1",
        "other");
    when(authorizationService.authorizedKnowledgeBaseIds(user, List.of("1")))
        .thenReturn(List.of(KB_ID));
  }

  @AfterEach
  void tearDown() {
    UserContextHolder.clear();
  }

  @Test
  void rrfHealthyControlHitsOnlyAuthorizedCategoryClause() {
    enableRrfMode();
    List<String> embedCalls = stubHealthyEmbeddings();
    when(sparseRecallService.recall(anyString(), anyList(), any(), anyInt())).thenReturn(List.of());

    KnowledgeRetrievalPort.RetrievalResult result = retrieve(QUERY, "contract");

    assertSingleAuthorizedContractHit(result);
    assertEquals(List.of(QUERY, LEFT, RIGHT), embedCalls);
    assertSearchesAuthorizedContract(3);
    assertRrfSparseCallsAuthorizedContract(3);
  }

  @Test
  void rrfEmbeddingFailureOnceKeepsLaterSubqueryVectorRecall() {
    enableRrfMode();
    List<String> embedCalls = stubFirstEmbeddingFailsOnce();
    when(sparseRecallService.recall(anyString(), anyList(), any(), anyInt())).thenReturn(List.of());

    KnowledgeRetrievalPort.RetrievalResult result = retrieve(QUERY, "contract");

    assertSingleAuthorizedContractHit(result);
    assertEquals(List.of(QUERY, LEFT, RIGHT), embedCalls, "其余子查询继续各自 embedding");
    assertSearchesAuthorizedContract(2);
    assertRrfSparseCallsAuthorizedContract(3);
  }

  @Test
  void rrfVectorQueryFailureOnceKeepsLaterSubqueryVectorRecall() {
    enableRrfMode();
    vectorStore.failFirstSearch = true;
    List<String> embedCalls = stubHealthyEmbeddings();
    when(sparseRecallService.recall(anyString(), anyList(), any(), anyInt())).thenReturn(List.of());

    KnowledgeRetrievalPort.RetrievalResult result = retrieve(QUERY, "contract");

    assertSingleAuthorizedContractHit(result);
    assertEquals(List.of(QUERY, LEFT, RIGHT), embedCalls);
    assertSearchesAuthorizedContract(3);
    assertRrfSparseCallsAuthorizedContract(3);
  }

  @Test
  void rrfHealthyEmptyRemainsMiss() {
    enableRrfMode();
    List<String> embedCalls = stubAllEmbeddingsMiss();
    when(sparseRecallService.recall(anyString(), anyList(), any(), anyInt())).thenReturn(List.of());

    KnowledgeRetrievalPort.RetrievalResult result = retrieve(QUERY, "contract");

    assertEquals(0, result.hitCount());
    assertEquals("", result.context());
    assertEquals(List.of(QUERY, LEFT, RIGHT), embedCalls);
    assertSearchesAuthorizedContract(3);
    assertRrfSparseCallsAuthorizedContract(3);
  }

  @Test
  void rrfEmbeddingFailureWithNoCandidatesReportsFailed() {
    enableRrfMode();
    List<String> embedCalls = stubFirstEmbeddingFailsThenNoHits();
    when(sparseRecallService.recall(anyString(), anyList(), any(), anyInt())).thenReturn(List.of());

    IllegalStateException failure =
        assertThrows(IllegalStateException.class, () -> retrieve(QUERY, "contract"));

    assertTrue(failure.getMessage().contains("向量检索失败"));
    assertEquals(List.of(QUERY, LEFT, RIGHT), embedCalls);
    assertSearchesAuthorizedContract(2);
    assertRrfSparseCallsAuthorizedContract(3);
  }

  @Test
  void rrfVectorFailureWithNoCandidatesReportsFailed() {
    enableRrfMode();
    vectorStore.failFirstSearch = true;
    List<String> embedCalls = stubAllEmbeddingsMiss();
    when(sparseRecallService.recall(anyString(), anyList(), any(), anyInt())).thenReturn(List.of());

    IllegalStateException failure =
        assertThrows(IllegalStateException.class, () -> retrieve(QUERY, "contract"));

    assertTrue(failure.getMessage().contains("向量检索失败"));
    assertEquals(List.of(QUERY, LEFT, RIGHT), embedCalls);
    assertSearchesAuthorizedContract(3);
    assertRrfSparseCallsAuthorizedContract(3);
  }

  @Test
  void rrfSparseHitStillKeepsLaterVectorUniqueClauseInCandidates() {
    enableRrfMode();
    List<String> embedCalls = stubFirstEmbeddingFailsOnce();
    when(sparseRecallService.recall(anyString(), anyList(), any(), anyInt()))
        .thenReturn(List.of(sparseCandidate()));

    KnowledgeRetrievalPort.RetrievalResult result = retrieve(QUERY, "contract");

    assertEquals(2, result.hitCount(), "全文命中不能掩盖后续子查询向量独有的条款");
    List<String> chunkIds = result.sources().stream().map(source -> source.chunkId()).toList();
    assertTrue(chunkIds.contains("55"));
    assertTrue(chunkIds.contains("88"));
    assertTrue(result.context().contains(UNIQUE_CLAUSE));
    assertTrue(result.context().contains(SPARSE_CLAUSE));
    assertFalse(result.context().contains(UNAUTHORIZED_CLAUSE));
    assertFalse(result.context().contains(WRONG_CATEGORY_CLAUSE));
    assertEquals(List.of(QUERY, LEFT, RIGHT), embedCalls);
    assertSearchesAuthorizedContract(2);
    assertRrfSparseCallsAuthorizedContract(3);
  }

  @Test
  void vectorOnlyHealthyControlHitsOnlyAuthorizedCategoryClause() {
    enableWeightedMode();
    List<String> embedCalls = stubHealthyEmbeddings();

    KnowledgeRetrievalPort.RetrievalResult result = retrieve(QUERY, "contract");

    assertSingleAuthorizedContractHit(result);
    assertEquals(List.of(QUERY, LEFT, RIGHT), embedCalls);
    assertSearchesAuthorizedContract(3);
    assertNoSparseCalls();
  }

  @Test
  void vectorOnlyEmbeddingFailureOnceKeepsLaterSubqueryVectorRecall() {
    enableWeightedMode();
    List<String> embedCalls = stubFirstEmbeddingFailsOnce();

    KnowledgeRetrievalPort.RetrievalResult result = retrieve(QUERY, "contract");

    assertSingleAuthorizedContractHit(result);
    assertEquals(List.of(QUERY, LEFT, RIGHT), embedCalls, "其余子查询继续各自 embedding");
    assertSearchesAuthorizedContract(2);
    assertNoSparseCalls();
  }

  @Test
  void vectorOnlyVectorQueryFailureOnceKeepsLaterSubqueryVectorRecall() {
    enableWeightedMode();
    vectorStore.failFirstSearch = true;
    List<String> embedCalls = stubHealthyEmbeddings();

    KnowledgeRetrievalPort.RetrievalResult result = retrieve(QUERY, "contract");

    assertSingleAuthorizedContractHit(result);
    assertEquals(List.of(QUERY, LEFT, RIGHT), embedCalls);
    assertSearchesAuthorizedContract(3);
    assertNoSparseCalls();
  }

  @Test
  void vectorOnlyHealthyEmptyRemainsMiss() {
    enableWeightedMode();
    List<String> embedCalls = stubAllEmbeddingsMiss();

    KnowledgeRetrievalPort.RetrievalResult result = retrieve(QUERY, "contract");

    assertEquals(0, result.hitCount());
    assertEquals("", result.context());
    assertEquals(List.of(QUERY, LEFT, RIGHT), embedCalls);
    assertSearchesAuthorizedContract(3);
    assertNoSparseCalls();
  }

  @Test
  void vectorOnlyEmbeddingFailureWithNoCandidatesReportsFailed() {
    enableWeightedMode();
    List<String> embedCalls = stubFirstEmbeddingFailsThenNoHits();

    IllegalStateException failure =
        assertThrows(IllegalStateException.class, () -> retrieve(QUERY, "contract"));

    assertTrue(failure.getMessage().contains("向量检索失败"));
    assertEquals(List.of(QUERY, LEFT, RIGHT), embedCalls);
    assertSearchesAuthorizedContract(2);
    assertNoSparseCalls();
  }

  @Test
  void vectorOnlyVectorFailureWithNoCandidatesReportsFailed() {
    enableWeightedMode();
    vectorStore.failFirstSearch = true;
    List<String> embedCalls = stubAllEmbeddingsMiss();

    IllegalStateException failure =
        assertThrows(IllegalStateException.class, () -> retrieve(QUERY, "contract"));

    assertTrue(failure.getMessage().contains("向量检索失败"));
    assertEquals(List.of(QUERY, LEFT, RIGHT), embedCalls);
    assertSearchesAuthorizedContract(3);
    assertNoSparseCalls();
  }

  private void enableRrfMode() {
    assertEquals(List.of(QUERY, LEFT, RIGHT), ConstraintQuerySplitter.split(QUERY));
    lenient().when(dynamicConfigProvider.getIfAvailable()).thenReturn(null);
  }

  private void enableWeightedMode() {
    assertEquals(List.of(QUERY, LEFT, RIGHT), ConstraintQuerySplitter.split(QUERY));
    when(dynamicConfigProvider.getIfAvailable()).thenReturn(dynamicConfigService);
    lenient()
        .when(dynamicConfigService.get(any(String.class), any(), any()))
        .thenAnswer(invocation -> invocation.getArgument(2));
    when(dynamicConfigService.get(eq("rag.retrieval.fusion.mode"), eq(String.class), eq("rrf")))
        .thenReturn("weighted");
  }

  private List<String> stubHealthyEmbeddings() {
    List<String> calls = new ArrayList<>();
    when(embeddingService.embed(anyString()))
        .thenAnswer(
            invocation -> {
              String route = invocation.getArgument(0);
              calls.add(route);
              return LEFT.equals(route) ? new float[] {1f, 0f} : new float[] {0f, 1f};
            });
    return calls;
  }

  private List<String> stubFirstEmbeddingFailsOnce() {
    List<String> calls = new ArrayList<>();
    AtomicInteger index = new AtomicInteger();
    when(embeddingService.embed(anyString()))
        .thenAnswer(
            invocation -> {
              String route = invocation.getArgument(0);
              calls.add(route);
              if (index.getAndIncrement() == 0) {
                throw new IllegalStateException("embedding down once");
              }
              return LEFT.equals(route) ? new float[] {1f, 0f} : new float[] {0f, 1f};
            });
    return calls;
  }

  private List<String> stubFirstEmbeddingFailsThenNoHits() {
    List<String> calls = new ArrayList<>();
    AtomicInteger index = new AtomicInteger();
    when(embeddingService.embed(anyString()))
        .thenAnswer(
            invocation -> {
              calls.add(invocation.getArgument(0));
              if (index.getAndIncrement() == 0) {
                throw new IllegalStateException("embedding down once");
              }
              return new float[] {0f, 1f};
            });
    return calls;
  }

  private List<String> stubAllEmbeddingsMiss() {
    List<String> calls = new ArrayList<>();
    when(embeddingService.embed(anyString()))
        .thenAnswer(
            invocation -> {
              calls.add(invocation.getArgument(0));
              return new float[] {0f, 1f};
            });
    return calls;
  }

  private void assertSingleAuthorizedContractHit(KnowledgeRetrievalPort.RetrievalResult result) {
    assertEquals(1, result.hitCount());
    assertEquals("55", result.sources().getFirst().chunkId());
    assertTrue(result.context().contains(UNIQUE_CLAUSE));
    assertFalse(result.context().contains(UNAUTHORIZED_CLAUSE));
    assertFalse(result.context().contains(WRONG_CATEGORY_CLAUSE));
  }

  private void assertSearchesAuthorizedContract(int expectedSearches) {
    assertEquals(expectedSearches, vectorStore.searches.size(), "实际向量查询调用次数");
    for (VectorSearchRequest request : vectorStore.searches) {
      assertEquals(List.of("1"), request.filter().get("knowledgeBaseId"));
      assertEquals("contract", request.filter().get("category"));
    }
  }

  private void assertRrfSparseCallsAuthorizedContract(int expectedCalls) {
    verify(sparseRecallService, times(expectedCalls))
        .recall(anyString(), anyList(), any(), anyInt());
    verify(sparseRecallService, times(expectedCalls))
        .recall(anyString(), eq(List.of(KB_ID)), eq("contract"), anyInt());
  }

  private void assertNoSparseCalls() {
    verify(sparseRecallService, never()).recall(anyString(), anyList(), any(), anyInt());
  }

  private RetrievalCandidate sparseCandidate() {
    return new RetrievalCandidate(
        new VectorSearchHit("88", "doc-sparse", 3.2d, SPARSE_CLAUSE, metadata("1", "contract")),
        3.2d);
  }

  private KnowledgeRetrievalPort.RetrievalResult retrieve(String query, String category) {
    return service()
        .retrieve(
            new KnowledgeRetrievalPort.RetrievalQuery(query, 1L, List.of("1"), 5, null, category));
  }

  private KnowledgeRetrievalServiceImpl service() {
    return new KnowledgeRetrievalServiceImpl(
        authorizationService,
        embeddingService,
        vectorStore,
        new RetrievalQueryRewriteService(modelProvider, dynamicConfigProvider),
        dynamicConfigProvider,
        sparseRecallService,
        new RrfFusion(),
        new DefaultWeightedReranker(new Bm25Scorer(), dynamicConfigProvider),
        null);
  }

  private static Map<String, Object> metadata(String kbId, String category) {
    Map<String, Object> metadata = new LinkedHashMap<>();
    metadata.put("knowledgeBaseId", kbId);
    metadata.put("category", category);
    metadata.put("filename", "composite-fault-isolation.md");
    metadata.put("pageNo", 0L);
    metadata.put("rowIndex", 0L);
    return metadata;
  }

  private static final class RecordingVectorStore implements CrmVectorStore {
    private final InMemoryVectorStore delegate = new InMemoryVectorStore();
    private final List<VectorSearchRequest> searches = new ArrayList<>();
    private boolean failFirstSearch;

    void seed(
        String id,
        String documentId,
        String chunkId,
        String text,
        float[] embedding,
        String kbId,
        String category) {
      delegate.upsert(
          new VectorRecord(id, documentId, chunkId, 0, text, embedding, metadata(kbId, category)));
    }

    @Override
    public void upsert(VectorRecord record) {
      delegate.upsert(record);
    }

    @Override
    public void upsertAll(List<VectorRecord> records) {
      delegate.upsertAll(records);
    }

    @Override
    public List<VectorSearchHit> search(VectorSearchRequest request) {
      searches.add(request);
      if (failFirstSearch && searches.size() == 1) {
        throw new IllegalStateException("vector search down once");
      }
      return delegate.search(request);
    }

    @Override
    public void deleteByDocumentId(String documentId) {
      delegate.deleteByDocumentId(documentId);
    }
  }
}
