package com.slz.crm.platform.contract;

/** 检索参数单一真相源：topK/minScore 缺省值全工程只在此声明一次，置放于 {@code platform.contract} 以避免模块循环依赖。 */
public final class RetrievalDefaults {

  /** 混合检索默认进入上下文的片段数（与文档及质量基准保持一致）。 */
  public static final int TOP_K = 5;

  /** 向量召回默认相似度下限。 */
  public static final double MIN_SCORE = 0.20D;

  private RetrievalDefaults() {}
}
