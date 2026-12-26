package com.slz.crm.platform.config;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 动态配置键三档定级封闭表（OPERATIONAL 608 可写 / COST 与 STRUCTURAL 仅超管可写），与 {@link DynamicConfigKeyRegistry}
 * 全集一一对应。
 *
 * <p>解析顺序：sensitive=true 映射 COST → 显式登记表 → 默认 OPERATIONAL；封闭性由 {@code ConfigKeyTierPolicyTest} 校验。
 */
public final class ConfigKeyTierPolicy {

  private ConfigKeyTierPolicy() {}

  /** OPERATIONAL 档封闭集（运营调参，608 权限可写） */
  private static final Set<String> OPERATIONAL_KEYS =
      Set.of(
          "ai.prompt.system",
          "rag.retrieval.topK",
          "rag.retrieval.minScore",
          // fix-citation-threshold-config 任务 1.3：引用对齐三阈值 = 检索质量调参，无模型边际成本、
          // 不改库结构/入库语义 → 与 minScore 同档（OPERATIONAL）。
          "rag.retrieval.citation.keepMin",
          "rag.retrieval.citation.remapMin",
          "rag.retrieval.citation.tieMargin",
          "rag.retrieval.strictKb",
          "rag.retrieval.query-rewrite.enabled",
          "rag.retrieval.fusion.mode",
          "rag.retrieval.fusion.rrf-k",
          "rag.retrieval.rerank.vector-weight",
          "rag.retrieval.rerank.bm25-weight",
          "rag.retrieval.rerank.candidate-multiplier",
          "rag.retrieval.image-text-route-weight",
          "rag.retrieval.image-vector-route-weight",
          // image-retrieval-threshold-gate 任务 1.1：图像同图判别阈值 = 召回质量调参（无模型边际成本、
          // 不改库结构、零新权限）→ 与文本 minScore 同档（OPERATIONAL，复用 608）。
          "rag.retrieval.image-similarity-threshold",
          "rag.context.neighbors",
          "rag.context.parent-expand",
          "rag.intent.filterEnabled",
          "rag.intent.categories",
          "rag.intent.keywords",
          "business.assist.reminderEnabled",
          "business.feature.aiAssistantEnabled",
          "business.assistant.imageCacheMaxEntries",
          "platform.resilience.failure-threshold",
          "platform.resilience.open-duration-ms",
          "platform.resilience.failure-threshold.model-chat",
          "platform.resilience.open-duration-ms.model-chat",
          "platform.resilience.failure-threshold.model-embed",
          "platform.resilience.open-duration-ms.model-embed",
          "platform.resilience.failure-threshold.model-vision",
          "platform.resilience.open-duration-ms.model-vision",
          "platform.resilience.failure-threshold.vector-qdrant",
          "platform.resilience.open-duration-ms.vector-qdrant",
          "platform.resilience.failure-threshold.storage-minio",
          "platform.resilience.open-duration-ms.storage-minio");

  /** COST 档封闭集（27 键：成本开关，超管专写） */
  private static final Set<String> COST_KEYS =
      Set.of(
          "business.rateLimit.perMinute",
          "business.quota.maxTokensPerSession",
          "rag.retrieval.admin-vector.enabled",
          "rag.retrieval.vision-pdf.enabled",
          "rag.retrieval.vision-pdf.min-text-chars",
          "rag.retrieval.vision-pdf.max-pages",
          "rag.retrieval.image-slice-ingest.enabled",
          "rag.retrieval.image-slice-ingest.kb-allowlist",
          "rag.retrieval.image-slice-ingest.max-images-per-document",
          "rag.retrieval.image-vector-ingest.enabled",
          "rag.retrieval.rerank.mode",
          "rag.retrieval.rerank.llm.timeout-ms",
          "rag.retrieval.rerank.llm.max-candidates",
          "rag.context.token-budget",
          "rag.context.compressor.mode",
          "rag.context.compressor.llm.timeout-ms",
          "rag.query.multi-query.enabled",
          "rag.query.multi-query.variants",
          "rag.query.hyde.enabled",
          "rag.query.hyde.timeout-ms",
          "rag.query.derived-questions.enabled",
          "rag.query.derived-questions.max-per-chunk",
          "rag.ingest.replay-enabled",
          "rag.ingest.replay-batch-size",
          "rag.generation.selfrag.mode",
          "rag.generation.selfrag.llm.timeout-ms",
          "rag.generation.selfrag.llm.max-claims");

  /** STRUCTURAL 档封闭集（5 键：变更管理，超管专写） */
  private static final Set<String> STRUCTURAL_KEYS =
      Set.of(
          "rag.retrieval.chunkSize",
          "rag.retrieval.chunkOverlap",
          "rag.chunking.strategy",
          "rag.chunking.max-chunk-size",
          "business.dataScope.enabled");

  /** 键 → 档位（三封闭集拼装，启动期一次性构建） */
  private static final Map<String, ConfigKeyTier> TIERS = buildTiers();

  private static Map<String, ConfigKeyTier> buildTiers() {
    Map<String, ConfigKeyTier> tiers = new LinkedHashMap<>();
    for (String key : OPERATIONAL_KEYS) {
      tiers.put(key, ConfigKeyTier.OPERATIONAL);
    }
    for (String key : COST_KEYS) {
      if (tiers.put(key, ConfigKeyTier.COST) != null) {
        throw new IllegalStateException("定级表键跨档重复登记：" + key);
      }
    }
    for (String key : STRUCTURAL_KEYS) {
      if (tiers.put(key, ConfigKeyTier.STRUCTURAL) != null) {
        throw new IllegalStateException("定级表键跨档重复登记：" + key);
      }
    }
    return Collections.unmodifiableMap(tiers);
  }

  /**
   * 解析键的权限档位：sensitive=true 防御性映射 COST → 显式登记表 → 默认 OPERATIONAL。
   *
   * @param def 配置键定义（须来自注册表或测试自建）
   */
  public static ConfigKeyTier tierOf(ConfigKeyDefinition def) {
    ConfigKeyTier result;
    if (def.sensitive()) {
      result = ConfigKeyTier.COST;
    } else {
      result = TIERS.getOrDefault(def.key(), ConfigKeyTier.OPERATIONAL);
    }
    return result;
  }

  /**
   * @return OPERATIONAL 档封闭集（只读）
   */
  public static Set<String> operationalKeys() {
    return Collections.unmodifiableSet(OPERATIONAL_KEYS);
  }

  /**
   * @return COST 档封闭集（只读）
   */
  public static Set<String> costKeys() {
    return Collections.unmodifiableSet(COST_KEYS);
  }

  /**
   * @return STRUCTURAL 档封闭集（只读）
   */
  public static Set<String> structuralKeys() {
    return Collections.unmodifiableSet(STRUCTURAL_KEYS);
  }
}
