package com.slz.crm.quality;

import java.util.List;
import java.util.Set;

/**
 * RAG 质量基准单条用例；边界用例（{@code expectedChunkIds} 为空）要求不召回且不伪造引用。
 *
 * @param id 用例编号
 * @param category 类别：文本/表格/图片/词法精确/边界/失配/时间限定
 * @param question 检索问题
 * @param history 本轮之前的对话历史（user/assistant 成对，单轮用例为空表）
 * @param expectedChunkIds 应召回的黄金片段占位 id，基准运行前由数据准备 runner 替换为真实入库 chunkId
 * @param expectedAnswerPoints 答案应覆盖的要点（答案一致性评估用）
 * @param useKnowledgeBase 是否走知识库（边界闲聊用例为 false）
 */
public record RagBenchmarkCase(
    String id,
    Category category,
    String question,
    List<HistoryTurn> history,
    Set<String> expectedChunkIds,
    List<String> expectedAnswerPoints,
    boolean useKnowledgeBase) {

  /** 单轮用例兼容构造：history 视为空表。 */
  public RagBenchmarkCase(
      String id,
      Category category,
      String question,
      Set<String> expectedChunkIds,
      List<String> expectedAnswerPoints,
      boolean useKnowledgeBase) {
    this(
        id,
        category,
        question,
        List.of(),
        expectedChunkIds,
        expectedAnswerPoints,
        useKnowledgeBase);
  }

  /**
   * 一条对话轮次（多轮用例的上下文单元）。
   *
   * @param userText 该轮用户问句
   * @param assistantText 该轮助手回答
   */
  public record HistoryTurn(String userText, String assistantText) {}

  /** 基准问题类别。 */
  public enum Category {
    /** 纯文本文档问答。 */
    TEXT,
    /** 表格/结构化行问答（rowIndex 锚点）。 */
    TABLE,
    /** 图片理解问答（图文双路检索）。 */
    IMAGE,
    /** 词法精确型：考察纯向量检索对型号/编号/专名的短板及混合检索精确召回能力。 */
    LEXICAL,
    /** 边界：闲聊、零命中、越权等——考察诚实生成而非强行召回。 */
    EDGE,
    /** 查询-文档词汇失配：question 与黄金片段词面重叠极低，考察查询改写桥接用语差异的能力。 */
    MISMATCH,
    /** 时间限定类：含相对时间词且对应静态语料周期口径，不依赖实时数据。 */
    TEMPORAL
  }
}
