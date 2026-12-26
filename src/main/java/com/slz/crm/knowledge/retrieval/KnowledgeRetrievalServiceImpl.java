package com.slz.crm.knowledge.retrieval;

import com.slz.crm.knowledge.auth.KnowledgeBaseAuthorizationService;
import com.slz.crm.knowledge.embedding.EmbeddingService;
import com.slz.crm.knowledge.vector.ImageVectorStore;
import com.slz.crm.platform.contract.CrmVectorStore;
import com.slz.crm.platform.contract.DynamicConfigService;
import com.slz.crm.platform.contract.RetrievalDefaults;
import com.slz.crm.platform.contract.SourceReference;
import com.slz.crm.platform.contract.UserContext;
import com.slz.crm.platform.contract.UserContextHolder;
import com.slz.crm.platform.contract.VectorSearchHit;
import com.slz.crm.platform.contract.VectorSearchRequest;
import com.slz.crm.server.ai.port.KnowledgeRetrievalPort;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

/**
 * 知识库生产检索实现：授权 → 改写 → 双路召回（向量+稀疏）→ RRF 融合 → 重排 → 路由融合 → topK。
 *
 * <p>方案16补全 + 方案08升级（complete-hybrid-retrieval-and-rerank）：在纯向量召回之外接入 语料级稀疏召回路（{@link
 * SparseRecallService}），两路 RRF 融合（weighted 模式回退升级前行为）； 重排器可插拔（默认 = 向量/BM25 归一化加权，可选 LLM 重排）。
 * 图文路由融合与 topK 流程保持不变，仅插入新环节。
 *
 * <p>方案04/10（add-context-compression-and-enrichment）：topK 截取后接上下文组装器 {@link ContextBuilder}——邻居增强 +
 * 超预算压缩；未装配（兼容构造）时保持升级前纯拼接。
 *
 * <p>multimodal-shared-space（任务 4.2）：图片路改查独立 image 集合（{@link ImageVectorStore}，视觉向量维度可 ≠ 文本维度），
 * 文本路仍在 {@code knowledge_chunk}；两路按 {@code documentId:chunkId} 融合，异构空间不误合并。
 */
@Service
public class KnowledgeRetrievalServiceImpl implements KnowledgeRetrievalPort {
  private static final Logger LOG = LoggerFactory.getLogger(KnowledgeRetrievalServiceImpl.class);

  /**
   * 缺省 topK/minScore 引用单一真相源 {@link RetrievalDefaults}（TASK-18，漂移由 RetrievalParamTruthSourceTest
   * 门禁拦截；取值消费在 {@link RetrievalConfigResolver}，常量落点按门禁契约保留本类）。
   */
  static final int DEFAULT_TOP_K = RetrievalDefaults.TOP_K;

  static final double DEFAULT_MIN_SCORE = RetrievalDefaults.MIN_SCORE;

  private static final String RERANK_MODE_KEY = "rag.retrieval.rerank.mode";
  private static final String RERANK_MODE_LLM = "llm";

  private final KnowledgeBaseAuthorizationService authorizationService;
  private final EmbeddingService embeddingService;
  private final CrmVectorStore vectorStore;
  private final RetrievalQueryRewriteService queryRewriteService;
  private final ObjectProvider<DynamicConfigService> dynamicConfigProvider;

  /** 稀疏召回路；null = 关闭（回退纯向量单路，兼容既有装配与测试）。 */
  private final SparseRecallService sparseRecallService;

  /** RRF 融合器（任务 3.1）；null = 兼容构造下不可用。 */
  private final RrfFusion rrfFusion;

  /** 默认重排器：向量/BM25 归一化加权（任务 4.1，行为等价搬运）。 */
  private final DefaultWeightedReranker defaultReranker;

  /** LLM 重排器（任务 4.2，默认关闭）；null = 兼容构造下不可用。 */
  private final LlmReranker llmReranker;

  /** 上下文组装器（提案3：邻居增强 + 超预算压缩）；null = 兼容构造下升级前纯拼接。 */
  private final ContextBuilder contextBuilder;

  /** 多查询变体生成器（提案5 任务 1.1，默认关闭）；null = 兼容构造下不可用。 */
  private final MultiQueryRewriteService multiQueryRewriteService;

  /** HyDE 假设答案扩展器（提案5 任务 2.1，默认关闭）；null = 兼容构造下不可用。 */
  private final HydeQueryExpander hydeQueryExpander;

  /** 多路并行召回执行器（提案5 任务 1.2）；null = 变体路退化为不可用。 */
  private final Executor routeExecutor;

  /** 动态配置解析协作类（任务 6.3 拆出）。 */
  private final RetrievalConfigResolver configResolver;

  /** 多查询/HyDE 变体路协作类（任务 6.3 拆出）。 */
  private final VariantRouteCollaborator variantRoutes;

  /** per-KB 覆盖读取服务（add-per-kb-retrieval-strategy-override 任务 3.3；字段注入以免改兼容构造签名）。 */
  @Autowired(required = false)
  private KbRetrievalStrategyService kbStrategyService;

  /**
   * 图片视觉向量库（multimodal-shared-space 任务 4.2；字段注入以免改兼容构造签名）。
   *
   * <p>null = 未装配（裁剪装配/单测）：图片路退回文本集合，行为与升级前一致。
   */
  @Autowired(required = false)
  private ImageVectorStore imageVectorStore;

  @Autowired
  public KnowledgeRetrievalServiceImpl(
      KnowledgeBaseAuthorizationService authorizationService,
      EmbeddingService embeddingService,
      CrmVectorStore vectorStore,
      RetrievalQueryRewriteService queryRewriteService,
      ObjectProvider<DynamicConfigService> dynamicConfigProvider,
      SparseRecallService sparseRecallService,
      RrfFusion rrfFusion,
      DefaultWeightedReranker defaultReranker,
      LlmReranker llmReranker,
      ContextBuilder contextBuilder,
      MultiQueryRewriteService multiQueryRewriteService,
      HydeQueryExpander hydeQueryExpander,
      @Qualifier("embeddingTaskExecutor") Executor routeExecutor) {
    this.authorizationService = authorizationService;
    this.embeddingService = embeddingService;
    this.vectorStore = vectorStore;
    this.queryRewriteService = queryRewriteService;
    this.dynamicConfigProvider = dynamicConfigProvider;
    this.sparseRecallService = sparseRecallService;
    this.rrfFusion = rrfFusion;
    this.defaultReranker = defaultReranker;
    this.llmReranker = llmReranker;
    this.contextBuilder = contextBuilder;
    this.multiQueryRewriteService = multiQueryRewriteService;
    this.hydeQueryExpander = hydeQueryExpander;
    this.routeExecutor = routeExecutor;
    this.configResolver =
        new RetrievalConfigResolver(dynamicConfigProvider, () -> kbStrategyService);
    this.variantRoutes =
        new VariantRouteCollaborator(
            embeddingService,
            multiQueryRewriteService,
            hydeQueryExpander,
            routeExecutor,
            this::recallTextRoute);
  }

  /** 兼容构造（提案4 十参）：不接提案5 查询侧增强（多查询/HyDE 关闭）。 */
  public KnowledgeRetrievalServiceImpl(
      KnowledgeBaseAuthorizationService authorizationService,
      EmbeddingService embeddingService,
      CrmVectorStore vectorStore,
      RetrievalQueryRewriteService queryRewriteService,
      ObjectProvider<DynamicConfigService> dynamicConfigProvider,
      SparseRecallService sparseRecallService,
      RrfFusion rrfFusion,
      DefaultWeightedReranker defaultReranker,
      LlmReranker llmReranker,
      ContextBuilder contextBuilder) {
    this(
        authorizationService,
        embeddingService,
        vectorStore,
        queryRewriteService,
        dynamicConfigProvider,
        sparseRecallService,
        rrfFusion,
        defaultReranker,
        llmReranker,
        contextBuilder,
        null,
        null,
        null);
  }

  /** 兼容构造（提案2 九参）：不接上下文组装器（升级前纯拼接行为）。 */
  public KnowledgeRetrievalServiceImpl(
      KnowledgeBaseAuthorizationService authorizationService,
      EmbeddingService embeddingService,
      CrmVectorStore vectorStore,
      RetrievalQueryRewriteService queryRewriteService,
      ObjectProvider<DynamicConfigService> dynamicConfigProvider,
      SparseRecallService sparseRecallService,
      RrfFusion rrfFusion,
      DefaultWeightedReranker defaultReranker,
      LlmReranker llmReranker) {
    this(
        authorizationService,
        embeddingService,
        vectorStore,
        queryRewriteService,
        dynamicConfigProvider,
        sparseRecallService,
        rrfFusion,
        defaultReranker,
        llmReranker,
        null);
  }

  /** 兼容构造：不接稀疏路/RRF/LLM 重排（纯向量单路 + 路内加权，升级前行为）。 */
  public KnowledgeRetrievalServiceImpl(
      KnowledgeBaseAuthorizationService authorizationService,
      EmbeddingService embeddingService,
      CrmVectorStore vectorStore,
      RetrievalQueryRewriteService queryRewriteService,
      Bm25Scorer bm25Scorer,
      ObjectProvider<DynamicConfigService> dynamicConfigProvider) {
    this(
        authorizationService,
        embeddingService,
        vectorStore,
        queryRewriteService,
        dynamicConfigProvider,
        null,
        null,
        new DefaultWeightedReranker(bm25Scorer, dynamicConfigProvider),
        null);
  }

  @Override
  @SuppressWarnings("PMD.AvoidCatchingGenericException") // 多查询路join降级兜底：各异步路异常源多，单路失败跳过不影响他路
  public KnowledgeRetrievalPort.RetrievalResult retrieve(
      KnowledgeRetrievalPort.RetrievalQuery query) {
    UserContext user = UserContextHolder.require();
    if (query.userId() != null && !Objects.equals(query.userId(), user.userId())) {
      throw new SecurityException("检索用户与当前登录用户不一致");
    }
    if (query.query() == null || query.query().isBlank()) {
      throw new IllegalArgumentException("检索 query 不能为空");
    }

    List<Long> knowledgeBaseIds =
        authorizationService.authorizedKnowledgeBaseIds(user, query.kbScope());
    KnowledgeRetrievalPort.RetrievalResult result;
    if (knowledgeBaseIds.isEmpty()) {
      result = KnowledgeRetrievalPort.RetrievalResult.empty();
    } else {
      result = retrieveFromKnowledgeBases(query, knowledgeBaseIds);
    }
    return result;
  }

  /**
   * 授权 KB 非空时的主检索链路：改写 → 多路文本召回融合 → 重排 → 文图融合 → 构建结果。
   *
   * <p>add-per-kb-retrieval-strategy-override 任务 3.3：授权收敛后 kbScope 恰 1 库时取该库 id 传入解析 重载（{@code
   * singleKbId}，单库作用域才应用 per-KB 覆盖）；多库/全库/空 → null（走全局）。除该传参外主链路逻辑零改动。
   */
  private KnowledgeRetrievalPort.RetrievalResult retrieveFromKnowledgeBases(
      KnowledgeRetrievalPort.RetrievalQuery query, List<Long> knowledgeBaseIds) {
    Long singleKbId = knowledgeBaseIds.size() == 1 ? knowledgeBaseIds.get(0) : null;
    String retrievalQuery = queryRewriteService.rewrite(query.query());
    // D17 收尾（complete-hybrid-retrieval-and-rerank 任务 2.1）：意图类目两路同语义过滤，空 = 不过滤
    String category = normalizeCategory(query.intentCategory());
    int topK = configResolver.resolveTopK(query.topK(), singleKbId);
    double minScore = configResolver.resolveMinScore(singleKbId);
    int candidateLimit = topK * configResolver.resolveCandidateMultiplier(singleKbId);
    boolean hasImageVector = query.imageVector() != null && query.imageVector().length > 0;

    List<RetrievalCandidate> fusedTextCandidates =
        recallAllTextRoutes(
            retrievalQuery, knowledgeBaseIds, category, candidateLimit, minScore, singleKbId);

    Reranker reranker = activeReranker();
    List<RetrievalCandidate> textCandidates = reranker.rerank(retrievalQuery, fusedTextCandidates);
    // image-retrieval-threshold-gate 任务 2.1：图像路改传独立同图阈值（不再复用文本 minScore 0.20）；
    // 任务 2.2：近重复图降权放在重排之后（默认重排器用 hit.score 做 min-max，会抹平召回期打折）。
    List<RetrievalCandidate> imageCandidates =
        hasImageVector
            ? ImageSimilarityGate.downWeightNearDuplicates(
                reranker.rerank(
                    retrievalQuery,
                    recallImage(
                        query.imageVector(),
                        knowledgeBaseIds,
                        category,
                        candidateLimit,
                        configResolver.resolveImageSimilarityThreshold(singleKbId))))
            : List.of();
    List<RetrievalCandidate> candidates =
        configResolver.fuseRoutes(textCandidates, imageCandidates, singleKbId).stream()
            .sorted(Comparator.comparingDouble(RetrievalCandidate::rerankScore).reversed())
            .limit(topK)
            .toList();
    return toRetrievalResult(candidates);
  }

  /**
   * 文本多路召回并融合：改写后确定性拆「A后B/A且B」为原查询+左右路，每路 embed+文本召回； 切不出时仍仅 1 次 embed。V1
   * 六参（this.rrfFusion==null）也必须能融多路 → 本地 new RrfFusion。 提案5 多查询/HyDE 仍仅在 RRF 且 this.rrfFusion
   * 非空时叠加（默认关，行为不变）。
   */
  private List<RetrievalCandidate> recallAllTextRoutes(
      String retrievalQuery,
      List<Long> knowledgeBaseIds,
      String category,
      int candidateLimit,
      double minScore,
      Long singleKbId) {
    List<List<RetrievalCandidate>> routes = new ArrayList<>();
    List<String> constraintQueries = ConstraintQuerySplitter.split(retrievalQuery);
    RetrievalRouteFaultGuard guard = new RetrievalRouteFaultGuard();
    for (String routeQuery : constraintQueries) {
      routes.add(
          recallTextRoute(
              routeQuery,
              guard.embed(embeddingService, routeQuery),
              knowledgeBaseIds,
              category,
              candidateLimit,
              minScore,
              singleKbId,
              guard));
    }
    boolean multiRouteEnabled = configResolver.useRrfFusion(singleKbId) && rrfFusion != null;
    List<CompletableFuture<List<RetrievalCandidate>>> variantFutures =
        multiRouteEnabled
            ? variantRoutes.submitVariantRoutes(
                retrievalQuery, knowledgeBaseIds, category, candidateLimit, minScore)
            : List.of();
    if (multiRouteEnabled) {
      variantRoutes.addHydeRoute(
          retrievalQuery, routes, knowledgeBaseIds, category, candidateLimit, minScore);
    }
    variantRoutes.collectVariantRoutes(routes, variantFutures);
    List<RetrievalCandidate> fused =
        variantRoutes.fuseTextRoutes(routes, rrfFusion, configResolver.resolveRrfK(singleKbId));
    guard.rejectEmptyOnFailure(fused);
    return fused;
  }

  /** 由最终候选集构建检索结果：空候选返回空结果，否则映射来源引用并携带上下文 */
  private KnowledgeRetrievalPort.RetrievalResult toRetrievalResult(
      List<RetrievalCandidate> candidates) {
    KnowledgeRetrievalPort.RetrievalResult result;
    if (candidates.isEmpty()) {
      result = KnowledgeRetrievalPort.RetrievalResult.empty();
    } else {
      List<SourceReference> sources =
          candidates.stream()
              .map(candidate -> toSourceReference(candidate.hit(), candidate.rerankScore()))
              .toList();
      result =
          new KnowledgeRetrievalPort.RetrievalResult(
              buildContext(candidates), sources, candidates.size());
    }
    return result;
  }

  /** 文本路召回（6 参版本，VariantRouteCollaborator 方法引用用）：多查询/HyDE 变体路走全局（singleKbId=null）。 */
  private List<RetrievalCandidate> recallTextRoute(
      String query,
      float[] queryVector,
      List<Long> knowledgeBaseIds,
      String category,
      int candidateLimit,
      double minScore) {
    return recallTextRoute(
        query,
        queryVector,
        knowledgeBaseIds,
        category,
        candidateLimit,
        minScore,
        null,
        new RetrievalRouteFaultGuard());
  }

  /**
   * 文本路召回（含 per-KB 单库作用域与向量路故障降级）：融合模式 {@code rag.retrieval.fusion.mode = rrf | weighted}； {@code
   * weighted} 为升级前纯向量行为。嵌入/向量查询失败时由 {@link RetrievalRouteFaultGuard}
   * 降级向量路并继续稀疏路，最终无候选再由主链抛错区分于正常空结果。
   */
  private List<RetrievalCandidate> recallTextRoute(
      String query,
      float[] queryVector,
      List<Long> knowledgeBaseIds,
      String category,
      int candidateLimit,
      double minScore,
      Long singleKbId,
      RetrievalRouteFaultGuard guard) {
    List<RetrievalCandidate> vectorCandidates =
        guard.vectorRecall(
            () -> recall(queryVector, knowledgeBaseIds, category, candidateLimit, minScore));
    List<RetrievalCandidate> result;
    if (sparseRecallService == null
        || rrfFusion == null
        || !configResolver.useRrfFusion(singleKbId)) {
      result = vectorCandidates;
    } else {
      List<RetrievalCandidate> sparseCandidates =
          sparseRecallService.recall(query, knowledgeBaseIds, category, candidateLimit);
      if (sparseCandidates.isEmpty()) {
        result = vectorCandidates;
      } else {
        result =
            rrfFusion.fuse(
                vectorCandidates, sparseCandidates, configResolver.resolveRrfK(singleKbId));
      }
    }
    return result;
  }

  /**
   * 每个知识库单独过滤，保证授权集合不能被伪造 metadata 放大；类目与授权叠加（只窄化不放大）。 提案5（任务 3.1）：衍生问题向量与原块共享
   * chunkId（命中即回原块），同键命中保留最高分一条， 防止同切片多向量挤占 topK；无衍生向量时键唯一，行为与升级前逐条一致。
   */
  private List<RetrievalCandidate> recall(
      float[] queryVector,
      List<Long> knowledgeBaseIds,
      String category,
      int candidateLimit,
      double minScore) {
    return recallIn(vectorStore, queryVector, knowledgeBaseIds, category, candidateLimit, minScore);
  }

  /**
   * 图片视觉路召回（multimodal-shared-space 任务 4.2）：真 query-by-image 查独立 image 集合。
   *
   * <p>空间选择：已装配 {@link ImageVectorStore} → 查 image 集合（视觉向量维度可 ≠ 文本维度）；未装配（裁剪装配/兼容构造） → 退回文本
   * 集合的旧单空间行为，但阈值不随回退放宽（见下）。
   *
   * <p>阈值（image-retrieval-threshold-gate 任务 2.2）：<b>不复用文本 {@code minScore}</b>，改用 {@code
   * rag.retrieval.image-similarity-threshold}（默认 0.9944）。向量库按「生产准入下限」{@link
   * ImageSimilarityGate#NEAR_DUPLICATE_FLOOR}（0.982）检索，再由 {@link ImageSimilarityGate#gate} 三档分档：同图
   * 正常召回 / 近似同图召回并打降权标记（重排后降权，见主链调用点） / 异图（&lt; 下限）过滤。
   *
   * <p>失败语义：图像路是增强路，任何失败（集合不可达、查询向量维度与 image 集合不符——例如命中缓存里升级前的文本降维向量）一律降级为
   * 空图片候选，文本检索与最终答案不受影响；绝不因图片路失败而拒绝整次检索。
   */
  @SuppressWarnings("PMD.AvoidCatchingGenericException") // 图片增强路降级边界：外呼/维度异常都不应打断文本检索
  private List<RetrievalCandidate> recallImage(
      float[] queryVector,
      List<Long> knowledgeBaseIds,
      String category,
      int candidateLimit,
      double similarityThreshold) {
    CrmVectorStore imageSpace = imageVectorStore == null ? vectorStore : imageVectorStore;
    double floor = ImageSimilarityGate.effectiveFloor(similarityThreshold);
    List<RetrievalCandidate> result;
    try {
      result =
          ImageSimilarityGate.gate(
              recallIn(imageSpace, queryVector, knowledgeBaseIds, category, candidateLimit, floor),
              similarityThreshold);
    } catch (Exception exception) {
      LOG.warn("图片视觉路召回失败，降级为无图片候选（文本检索继续）", exception);
      result = List.of();
    }
    return result;
  }

  /** 在指定向量空间按 KB 授权批量过滤召回（单次 MatchAny 查询，避免多库 N+1；空授权直接返回空）。 */
  private List<RetrievalCandidate> recallIn(
      CrmVectorStore space,
      float[] queryVector,
      List<Long> knowledgeBaseIds,
      String category,
      int candidateLimit,
      double minScore) {
    List<RetrievalCandidate> result = List.of();
    if (knowledgeBaseIds != null && !knowledgeBaseIds.isEmpty()) {
      List<String> kbIds =
          knowledgeBaseIds.stream()
              .filter(java.util.Objects::nonNull)
              .map(String::valueOf)
              .toList();
      if (!kbIds.isEmpty()) {
        Map<String, Object> filter =
            category == null
                ? Map.of("knowledgeBaseId", kbIds)
                : Map.of("knowledgeBaseId", kbIds, "category", category);
        Map<String, RetrievalCandidate> uniqueByChunk = new LinkedHashMap<>();
        ChunkBackedHitFilter.filter(
                space.search(
                    new VectorSearchRequest(queryVector, candidateLimit, minScore, filter)),
                chunkMapper)
            .stream()
            .filter(hit -> hit.text() != null && !hit.text().isBlank())
            .map(hit -> new RetrievalCandidate(hit, hit.score()))
            .forEach(
                candidate ->
                    uniqueByChunk.merge(
                        candidate.fusionKey(),
                        candidate,
                        (existing, replacement) ->
                            replacement.rerankScore() > existing.rerankScore()
                                ? replacement
                                : existing));
        result = List.copyOf(uniqueByChunk.values());
      }
    }
    return result;
  }

  /** 类目归一：null/空白 = 不过滤，其余去首尾空白后参与两路过滤。 */
  private String normalizeCategory(String intentCategory) {
    return intentCategory == null || intentCategory.isBlank() ? null : intentCategory.strip();
  }

  /**
   * 重排器选择（任务 4.2/4.3）：{@code rag.retrieval.rerank.mode = default | llm}（默认 default）； llm
   * 未装配（兼容构造）时同样落回默认链。
   */
  private Reranker activeReranker() {
    DynamicConfigService config = dynamicConfigProvider.getIfAvailable();
    String mode = config == null ? null : config.get(RERANK_MODE_KEY, String.class, "default");
    Reranker result = defaultReranker;
    if (mode != null && RERANK_MODE_LLM.equalsIgnoreCase(mode.strip()) && llmReranker != null) {
      result = llmReranker;
    }
    return result;
  }

  /**
   * 来源引用映射（add-kb-image-slice-retrieval 任务 2.1）：委托 {@link SourceReferenceFactory} 的单一实现，
   * 本类只保留调用点（图片切片 IMAGE 取值与文档来源共用同一映射入口，行为对既有来源零变化）。
   */
  private SourceReference toSourceReference(VectorSearchHit hit, double relevanceScore) {
    return SourceReferenceFactory.from(hit, relevanceScore);
  }

  /**
   * 上下文组装（提案3 任务 1.1）：委托 {@link ContextBuilder} 做邻居增强与超预算压缩； 未装配（兼容构造）时保持升级前 top-K 纯拼接，编号与 sources
   * 下标的映射不变。
   */
  private String buildContext(List<RetrievalCandidate> candidates) {
    return contextBuilder == null
        ? ContextBuilder.plainNumbered(candidates)
        : contextBuilder.build(candidates);
  }

  /** 检索时二次校验切片/所属文档仍有效（防御删除失败的残留向量或同文档并发摄取/重建回写导致的已删内容重新召回）。兼容构造未装配时跳过（旧单测语义），生产 Spring 装配必注入。 */
  @Autowired(required = false)
  private com.slz.crm.server.mapper.DocumentVectorChunkMapper chunkMapper;
}
