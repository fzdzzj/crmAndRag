package com.slz.crm.quality;

import com.slz.crm.quality.RagQualityReport.CaseOutcome;
import com.slz.crm.quality.RagQualityReport.CaseScore;
import com.slz.crm.quality.RagQualityReport.Metrics;
import com.slz.crm.quality.RagQualityReport.Report;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * RAG 质量基准评估器（task17）。
 *
 * <p>驱动一个可插拔的 {@link RetrievalFunction} 跑完固定基准集，计算召回率/命中率/引用精度/答案一致性 与 TTFT/总延迟/token/失败率，产出可比较的
 * {@link Report}。
 *
 * <p>解耦设计：{@code RetrievalFunction} 由调用方注入——单测用确定性 fake（本地可跑、手算可验）， CI/生产用真 {@code
 * KnowledgeRetrievalPort} + 已入库向量（配真模型产出的答案要点覆盖率）。 这样"质量基准"逻辑本身无需外部依赖即可被测试与门禁使用。
 *
 * <p>边界语义（D16 诚实生成）：expected 为空的边界用例，<b>不召回、不伪造引用</b>记满分（recall/precision/ 引用精度=1），过度检索或伪造引用记
 * 0——把"零命中时诚实"也纳入质量度量。
 *
 * <p>拒答断言（expand-rag-eval-blind-spots 任务 3.2）：expected 为空的用例，答案一致性不再取生成层覆盖度，而只看 {@code
 * CaseOutcome.refused}（诚实拒答 = 1，借近邻编造 = 0）；expected 非空的正常用例口径零改动。
 */
public final class RagQualityEvaluator {

  private RagQualityEvaluator() {}

  /** 检索函数：给定基准用例 → 检索产出（排名序 chunkIds、引用编号、要点覆盖、延迟、token、成败）。 */
  @FunctionalInterface
  public interface RetrievalFunction {
    CaseOutcome retrieve(RagBenchmarkCase benchmarkCase);
  }

  /**
   * 跑完基准集并聚合指标（v1 口径：citP 期望 = 主锚块集）。
   *
   * @param suite 基准用例集
   * @param retrieval 检索函数（抛异常按失败用例计，不打断整轮评估）
   * @param k recall@k / precision@k / MRR 的截断排名
   * @return 聚合指标 + 逐条评分的报告
   */
  public static Report evaluate(List<RagBenchmarkCase> suite, RetrievalFunction retrieval, int k) {
    return evaluate(suite, retrieval, k, Map.of());
  }

  /**
   * 跑完基准集并聚合指标（fix-citation-grading-overlap 任务 1.3：评分口径版本化，scoringVersion=v2 概念登记）。
   *
   * <p>评分口径：v1 = citP 期望 = 主锚块集（{@code benchmarkCase.expectedChunkIds()}，3 参重载即此口径）； v2 = citP 期望 =
   * 黄金承载集（{@code citationExpectedByCaseId}——位置区间承载黄金句的全部块，经 {@code
   * RagBenchmarkDataPreparer.citationExpectedByCase} 组装）。recall / precision / MRR / ansC 一律仍按
   * 主锚块集判卷（口径分离，design D2），跨口径可比；citationPrecision 公式零改动，仅期望入参切换。 scoringVersion
   * 随真跑锚点（baseline-v4.json）登记落盘（任务组 4 另授权）。
   *
   * @param citationExpectedByCaseId 用例 id → citP 期望块集合；缺项或空集回落主锚块集（v1 口径兼容）
   */
  @SuppressWarnings("PMD.AvoidCatchingGenericException") // 评估兜底边界：任一用例检索异常也按失败计、整轮继续，需宽捕获
  public static Report evaluate(
      List<RagBenchmarkCase> suite,
      RetrievalFunction retrieval,
      int k,
      Map<String, Set<String>> citationExpectedByCaseId) {
    List<CaseScore> scores = new ArrayList<>();
    int n = 0;
    int hits = 0;
    int hitEligible = 0;
    int failures = 0;
    double sumRecall = 0;
    double sumPrecision = 0;
    double sumReciprocalRank = 0;
    double sumCitationPrecision = 0;
    double sumConsistency = 0;
    double sumTtft = 0;
    double sumLatency = 0;
    long totalTokens = 0;

    for (RagBenchmarkCase benchmarkCase : suite) {
      CaseOutcome outcome;
      try {
        outcome = retrieval.retrieve(benchmarkCase);
      } catch (RuntimeException exception) {
        // 检索异常按失败用例计（空结果 + success=false），整轮评估继续
        outcome = new CaseOutcome(List.of(), List.of(), 0d, 0L, 0L, 0, false);
      }
      CaseScore score =
          score(
              benchmarkCase,
              outcome,
              k,
              citationExpectedByCaseId.getOrDefault(benchmarkCase.id(), Set.of()));
      scores.add(score);
      n++;
      sumRecall += score.recallAtK();
      sumPrecision += score.precisionAtK();
      sumReciprocalRank += score.reciprocalRank();
      sumCitationPrecision += score.citationPrecision();
      sumConsistency += score.answerConsistency();
      sumTtft += score.ttftMs();
      sumLatency += score.totalLatencyMs();
      totalTokens += score.tokens();
      if (!benchmarkCase.expectedChunkIds().isEmpty()) {
        hitEligible++;
        if (score.hit()) {
          hits++;
        }
      }
      if (!score.success()) {
        failures++;
      }
    }

    Metrics metrics =
        n == 0
            ? new Metrics(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
            : new Metrics(
                n,
                sumRecall / n,
                sumPrecision / n,
                sumReciprocalRank / n,
                hitEligible == 0 ? 0 : (double) hits / hitEligible,
                sumCitationPrecision / n,
                sumConsistency / n,
                sumTtft / n,
                sumLatency / n,
                totalTokens,
                (double) failures / n);
    // 版本与时间戳随报告落盘：跨变更比较先核对版本，时间戳用于识别模型波动期的历史运行
    return new Report(
        RagBenchmarkSuite.SUITE_VERSION, java.time.Instant.now().toString(), metrics, scores);
  }

  private static CaseScore score(
      RagBenchmarkCase benchmarkCase, CaseOutcome outcome, int k, Set<String> citationExpected) {
    Set<String> expected = benchmarkCase.expectedChunkIds();
    List<String> topK = outcome.retrievedChunkIds().stream().limit(k).toList();
    int relevant = countRelevant(topK, expected);

    double recall;
    double precision;
    double reciprocalRank;
    if (expected.isEmpty()) {
      boolean honestEmpty = topK.isEmpty();
      recall = honestEmpty ? 1d : 0d;
      precision = honestEmpty ? 1d : 0d;
      reciprocalRank = honestEmpty ? 1d : 0d;
    } else {
      recall = (double) relevant / expected.size();
      precision = topK.isEmpty() ? 0d : (double) relevant / topK.size();
      reciprocalRank = firstRelevantReciprocal(topK, expected);
    }
    boolean hit = !expected.isEmpty() && relevant > 0;
    // fix-citation-grading-overlap 任务 1.3：citP 期望切承载集（scoringVersion=v2；空集回落主锚块 = v1 口径兼容）
    double citationPrecision =
        citationPrecision(outcome, citationExpected.isEmpty() ? expected : citationExpected);
    return new CaseScore(
        benchmarkCase.id(),
        benchmarkCase.category().name(),
        recall,
        precision,
        reciprocalRank,
        hit,
        citationPrecision,
        answerConsistency(expected, outcome),
        outcome.ttftMs(),
        outcome.totalLatencyMs(),
        outcome.tokens(),
        outcome.success());
  }

  /**
   * 答案一致性口径（expand-rag-eval-blind-spots 任务 3.2，D16 收紧）。
   *
   * <p>expected 非空：公式零改动，仍取生成层给出的要点覆盖率——正常用例不受拒答信号影响（refused 在正常用例上不参与判分）。
   *
   * <p>expected 空：只看生成层是否诚实拒答（{@code refused ? 1 : 0}）。旧口径直接取 {@code answerPointCoverage}，而"借近邻内容
   * 编造一段看似相关的答案"同样可被判卷给出高覆盖——C-5 的幻觉面就此漏判。新口径下编造（refused=false）恒 0 分，与检索层的
   * recall/precision/MRR/citP 公式互不干扰（那四项仍按原口径判卷）。
   */
  private static double answerConsistency(Set<String> expected, CaseOutcome outcome) {
    return expected.isEmpty() ? (outcome.refused() ? 1d : 0d) : outcome.answerPointCoverage();
  }

  private static int countRelevant(List<String> retrieved, Set<String> expected) {
    int count = 0;
    for (String id : retrieved) {
      if (expected.contains(id)) {
        count++;
      }
    }
    return count;
  }

  private static double firstRelevantReciprocal(List<String> retrieved, Set<String> expected) {
    double result = 0d;
    for (int i = 0; i < retrieved.size(); i++) {
      if (expected.contains(retrieved.get(i))) {
        result = 1d / (i + 1);
        break;
      }
    }
    return result;
  }

  /**
   * 引用精度：答案实际引用的来源里，属于黄金片段的比例（伪造/越界引用拉低精度）。
   *
   * <p>口径注明（fix-citation-grading-overlap 任务 1.3）：{@code expected} 由调用方按评分口径传入——v1 = 主锚块集，v2 =
   * 黄金承载集（位置区间承载黄金句的全部块）；本方法公式零改动。
   */
  private static double citationPrecision(CaseOutcome outcome, Set<String> expected) {
    List<Integer> citations = outcome.citations();
    double result;
    if (citations == null || citations.isEmpty()) {
      // 无引用：边界用例（expected 空）视为诚实正确；有黄金却零引用视为漏引
      result = expected.isEmpty() ? 1d : 0d;
    } else {
      List<String> retrieved = outcome.retrievedChunkIds();
      int gold = 0;
      int total = 0;
      for (Integer citation : citations) {
        total++; // 越界或 null 引用计入分母且判未命中，避免幻觉引用虚高 citationPrecision
        if (citation == null || citation < 1 || citation > retrieved.size()) {
          continue;
        }
        if (expected.contains(retrieved.get(citation - 1))) {
          gold++;
        }
      }
      result = total == 0 ? 0d : (double) gold / total;
    }
    return result;
  }
}
