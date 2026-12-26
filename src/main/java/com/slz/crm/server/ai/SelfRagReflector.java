package com.slz.crm.server.ai;

import com.slz.crm.platform.contract.SourceReference;
import java.util.List;

/** Self-RAG 生成侧反思器抽象，挂载于流式收尾 {@code references} 组装前且仅在有检索来源时触发。 */
public interface SelfRagReflector {

  /** 无据断言或引用被剥除时追加的软降级尾注文本。 */
  String UNSUPPORTED_CLAIM_NOTE = "\n\n（未获知识库直接支持）";

  /**
   * 对答案及引用进行反思校验与过滤。
   *
   * @param answer 生成的答案文本（可为 null 或空）
   * @param sources 检索命中的来源片段列表
   * @param initialCitations 初始引用编号列表（1-based，为 null 时自答案中提取）
   * @return 反思结果（含过滤后的引用列表与软降级文本）
   */
  SelfRagResult reflect(
      String answer, List<SourceReference> sources, List<Integer> initialCitations);

  /**
   * 对答案及引用进行反思校验与过滤（从答案文本自动提取引用编号）。
   *
   * @param answer 生成的答案文本（可为 null 或空）
   * @param sources 检索命中的来源片段列表
   * @return 反思结果
   */
  default SelfRagResult reflect(String answer, List<SourceReference> sources) {
    return reflect(answer, sources, null);
  }
}
