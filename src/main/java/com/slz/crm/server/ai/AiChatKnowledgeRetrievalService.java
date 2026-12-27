package com.slz.crm.server.ai;

import com.slz.crm.platform.contract.DynamicConfigService;
import com.slz.crm.platform.contract.RetrievalDefaults;
import com.slz.crm.platform.contract.SourceReference;
import com.slz.crm.platform.contract.UserContext;
import com.slz.crm.server.ai.port.BusinessRetrievalPort;
import com.slz.crm.server.ai.port.KnowledgeRetrievalPort;
import java.util.ArrayList;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 助手双源检索编排（知识库 + 业务数据）：KB 关闭时不检索不注提示，开启零命中时注入诚实生成标记；业务检索异常时降级为空业务段。
 *
 * <p>检索条数取动态配置 {@code rag.retrieval.topK}，缺省回退 {@link RetrievalDefaults#TOP_K}。
 */
@Slf4j
@Component
public class AiChatKnowledgeRetrievalService {

  private static final String MISS_CONTEXT =
      """
            【知识库检索】本轮未命中知识库片段。请基于已掌握的信息诚实回答；\
            不要声称引用了知识库来源，也不要输出机械化的空结果提示。""";

  private static final String FAILURE_CONTEXT =
      """
            【知识库检索】本轮知识库检索发生故障，暂未能取得可用片段；这不等于知识库中没有相关规则。\
            请不要声称引用了知识库来源，必要时如实说明本轮未取得知识库依据。""";

  private static final String TOP_K_KEY = "rag.retrieval.topK";
  private static final int DEFAULT_TOP_K = RetrievalDefaults.TOP_K;

  private final ObjectProvider<KnowledgeRetrievalPort> retrievalPortProvider;
  private final ObjectProvider<DynamicConfigService> dynamicConfigProvider;
  private final ObjectProvider<BusinessRetrievalPort> businessRetrievalPortProvider;

  public AiChatKnowledgeRetrievalService(
      ObjectProvider<KnowledgeRetrievalPort> retrievalPortProvider,
      ObjectProvider<DynamicConfigService> dynamicConfigProvider,
      ObjectProvider<BusinessRetrievalPort> businessRetrievalPortProvider) {
    this.retrievalPortProvider = retrievalPortProvider;
    this.dynamicConfigProvider = dynamicConfigProvider;
    this.businessRetrievalPortProvider = businessRetrievalPortProvider;
  }

  /** 旧 4 参签名：userContext=null → 跳过业务检索（既有调用方行为逐字节不变）。 */
  public RetrievalOutcome retrieve(
      String query, Long userId, float[] imageVector, boolean useKnowledgeBase) {
    return retrieve(query, userId, imageVector, useKnowledgeBase, null);
  }

  /**
   * 任务 3.2：双源检索编排（知识库 + 业务数据）。
   *
   * <p>降级红线：业务端口未就绪/检索异常一律 WARN + 空业务段，主答流程与旧路径逐字节一致。
   */
  public RetrievalOutcome retrieve(
      String query,
      Long userId,
      float[] imageVector,
      boolean useKnowledgeBase,
      UserContext userContext) {
    RetrievalOutcome knowledge = retrieveKnowledge(query, userId, imageVector, useKnowledgeBase);
    RetrievalOutcome result;
    if (!useKnowledgeBase || userContext == null) {
      result = knowledge;
    } else {
      result =
          mergeWithBusiness(
              knowledge, retrieveBusiness(query, userContext, knowledge.sources().size() + 1));
    }
    return result;
  }

  /**
   * 业务检索段（任务 3.2）：端口未就绪/检索异常/零命中一律降级为 null（不追加业务段）， 编号接续知识库片段（numberStart=知识库来源数+1），topK 与知识库检索同源。
   */
  @SuppressWarnings("PMD.AvoidCatchingGenericException")
  // 业务检索端口多源外呼（向量库/数据权限），任何异常按空业务段降级，主答流程与旧路径逐字节一致（卡红线②）
  private BusinessRetrievalPort.BusinessRetrievalResult retrieveBusiness(
      String query, UserContext userContext, int numberStart) {
    BusinessRetrievalPort.BusinessRetrievalResult result;
    BusinessRetrievalPort port =
        businessRetrievalPortProvider == null
            ? null
            : businessRetrievalPortProvider.getIfAvailable();
    if (port == null) {
      log.warn("BusinessRetrievalPort 未就绪，业务检索段跳过");
      result = null;
    } else {
      try {
        BusinessRetrievalPort.BusinessRetrievalResult business =
            port.retrieve(
                new BusinessRetrievalPort.BusinessRetrievalQuery(
                    query, userContext, resolveTopK(), numberStart));
        if (business == null
            || business.hitCount() <= 0
            || business.context() == null
            || business.context().isBlank()) {
          result = null;
        } else {
          result = business;
        }
      } catch (Exception exception) {
        log.warn("业务数据检索失败，按空业务段降级继续生成", exception);
        result = null;
      }
    }
    return result;
  }

  /** 双源合并（任务 3.2）：业务段为空时与纯知识库路径逐字节一致（不追加空段分隔）；命中时 context 拼接、sources 追加。 */
  private RetrievalOutcome mergeWithBusiness(
      RetrievalOutcome knowledge, BusinessRetrievalPort.BusinessRetrievalResult business) {
    RetrievalOutcome result;
    if (business == null) {
      result = knowledge;
    } else {
      String base = knowledge.context() == null ? "" : knowledge.context();
      List<SourceReference> sources = new ArrayList<>(knowledge.sources());
      sources.addAll(business.sources());
      result =
          new RetrievalOutcome(
              base + "\n\n" + business.context(), sources, knowledge.knowledgeStatus());
    }
    return result;
  }

  /** 知识库单源检索（旧逻辑逐字节保留，仅方法化）。 */
  @SuppressWarnings("PMD.AvoidCatchingGenericException") // 检索端口外呼多源，失败按零命中降级继续生成
  private RetrievalOutcome retrieveKnowledge(
      String query, Long userId, float[] imageVector, boolean useKnowledgeBase) {
    RetrievalOutcome result;
    if (!useKnowledgeBase) {
      result = RetrievalOutcome.empty();
    } else {
      KnowledgeRetrievalPort port =
          retrievalPortProvider == null ? null : retrievalPortProvider.getIfAvailable();
      if (port == null) {
        log.warn("KnowledgeRetrievalPort 未就绪（检索未执行，属故障不是零命中）");
        result = RetrievalOutcome.failure();
      } else {
        try {
          KnowledgeRetrievalPort.RetrievalResult retrievalResult =
              port.retrieve(
                  new KnowledgeRetrievalPort.RetrievalQuery(
                      query, userId, List.of(), resolveTopK(), imageVector, null));
          if (retrievalResult == null) {
            result = RetrievalOutcome.failure();
          } else if (retrievalResult.hitCount() <= 0) {
            result = RetrievalOutcome.miss();
          } else if (retrievalResult.context() == null || retrievalResult.context().isBlank()) {
            result = RetrievalOutcome.failure();
          } else {
            result =
                new RetrievalOutcome(
                    toPromptContext(retrievalResult.context()),
                    retrievalResult.sources(),
                    RetrievalStatus.HIT);
          }
        } catch (Exception exception) {
          log.warn("知识库检索失败（属故障，不是零命中），按无知识上下文继续生成", exception);
          result = RetrievalOutcome.failure();
        }
      }
    }
    return result;
  }

  /**
   * 检索条数：动态配置 {@code rag.retrieval.topK}；未配置/&lt;1 回退真相源默认（与生产检索实现同源，一致性已由
   * RetrievalParamTruthSourceTest 门禁保证）。
   */
  private int resolveTopK() {
    DynamicConfigService config =
        dynamicConfigProvider == null ? null : dynamicConfigProvider.getIfAvailable();
    Integer configured =
        config == null ? null : config.get(TOP_K_KEY, Integer.class, DEFAULT_TOP_K);
    return configured == null || configured < 1 ? DEFAULT_TOP_K : configured;
  }

  private static final String KNOWLEDGE_HEADER =
      """
      【知识库检索】请优先使用以下片段；引用承重结论时在句尾使用 [编号]，\
      片段未支撑的内容不要编造来源。""";

  private String toPromptContext(String context) {
    return KNOWLEDGE_HEADER + "\n\n" + context.trim();
  }

  /** 将合并后的上下文按编号段拆分为结构化证据条目，供最终上下文预算统一排序与重编号。 */
  public static List<EvidenceItem> parseEvidenceItems(RetrievalOutcome outcome) {
    List<EvidenceItem> items = new ArrayList<>();
    if (outcome != null
        && outcome.hasSources()
        && outcome.context() != null
        && !outcome.context().isBlank()) {
      String text = outcome.context();
      List<SourceReference> sources = outcome.sources();
      java.util.regex.Matcher matcher =
          java.util.regex.Pattern.compile("(?m)^\\[(\\d+)]\\s*").matcher(text);
      List<int[]> spans = new ArrayList<>();
      List<Integer> numbers = new ArrayList<>();
      while (matcher.find()) {
        numbers.add(Integer.parseInt(matcher.group(1)));
        spans.add(new int[] {matcher.start(), matcher.end()});
      }
      if (spans.size() == sources.size()) {
        for (int i = 0; i < spans.size(); i++) {
          int bodyStart = spans.get(i)[1];
          int bodyEnd = i + 1 < spans.size() ? spans.get(i + 1)[0] : text.length();
          String body = stripSectionHeaderTail(text.substring(bodyStart, bodyEnd)).trim();
          SourceReference source = sources.get(i);
          SourceKind kind = isBusinessSource(source) ? SourceKind.BUSINESS : SourceKind.KNOWLEDGE;
          items.add(new EvidenceItem(kind, numbers.get(i), source, body));
        }
      }
    }
    return items;
  }

  private static String stripSectionHeaderTail(String segment) {
    int businessHeaderIdx = segment.indexOf("【业务数据检索】");
    String result = businessHeaderIdx >= 0 ? segment.substring(0, businessHeaderIdx) : segment;
    return result;
  }

  private static final java.util.Set<String> BUSINESS_SOURCE_TYPES =
      java.util.Set.of(
          "CUSTOMER", "BUSINESS_ACTIVITY", "SALES_OPPORTUNITY", "CONTRACT", "CONTACT_TASK");

  static boolean isBusinessSource(SourceReference source) {
    return source != null
        && source.sourceType() != null
        && BUSINESS_SOURCE_TYPES.contains(source.sourceType());
  }

  /** 证据来源大类。 */
  public enum SourceKind {
    KNOWLEDGE,
    BUSINESS
  }

  /** 单条结构化检索证据（正文与 SourceReference 绑定）。 */
  public record EvidenceItem(
      SourceKind kind, int originalNumber, SourceReference source, String bodyText) {}

  public enum RetrievalStatus {
    DISABLED,
    HIT,
    MISS,
    FAILED
  }

  public record RetrievalOutcome(
      String context, List<SourceReference> sources, RetrievalStatus knowledgeStatus) {
    public RetrievalOutcome {
      sources = sources == null ? List.of() : List.copyOf(sources);
    }

    /** 兼容旧构造：按是否有片段推断成功命中状态，避免调用方静默丢失新状态。 */
    public RetrievalOutcome(String context, List<SourceReference> sources) {
      this(
          context,
          sources,
          sources != null && !sources.isEmpty()
              ? RetrievalStatus.HIT
              : context == null ? RetrievalStatus.DISABLED : RetrievalStatus.MISS);
    }

    public static RetrievalOutcome empty() {
      return new RetrievalOutcome(null, List.of(), RetrievalStatus.DISABLED);
    }

    public static RetrievalOutcome miss() {
      return new RetrievalOutcome(MISS_CONTEXT, List.of(), RetrievalStatus.MISS);
    }

    public static RetrievalOutcome failure() {
      return new RetrievalOutcome(FAILURE_CONTEXT, List.of(), RetrievalStatus.FAILED);
    }

    public boolean hasSources() {
      return !sources.isEmpty();
    }
  }
}
