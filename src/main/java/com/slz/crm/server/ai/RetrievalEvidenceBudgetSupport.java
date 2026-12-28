package com.slz.crm.server.ai;

import com.slz.crm.platform.contract.SourceReference;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;

/** 知识与业务双源检索证据的共享预算分配、重编号与引用一致性校验协作类。 */
@Slf4j
final class RetrievalEvidenceBudgetSupport {

  private static final int MIN_SINGLE_EVIDENCE_CHARS = 80;
  private static final String KNOWLEDGE_HEADER =
      "【知识库检索】请优先使用以下片段；引用承重结论时在句尾使用 [编号]，片段未支撑的内容不要编造来源。\n\n";
  private static final String BUSINESS_HEADER =
      "【业务数据检索】以下是权限范围内的客户、商业活动、销售商机、合同与跟进任务数据片段；" + "引用承重结论时在句尾使用 [编号]，片段未支撑的内容不要编造来源。\n\n";
  private static final Pattern CITATION_MARKER = Pattern.compile("(?m)^\\[(\\d+)]\\s*");

  private RetrievalEvidenceBudgetSupport() {}

  record SelectedEvidence(String context, List<SourceReference> sources) {}

  /** 知识与业务双源共享预算：按 relevanceScore 降序选优，再按原展示次序重排并连续重编号 [1]..[k]。 */
  static SelectedEvidence selectTopEvidenceWithinBudget(
      List<AiChatKnowledgeRetrievalService.EvidenceItem> items, int budgetChars) {
    SelectedEvidence result;
    if (items.isEmpty() || budgetChars <= 0) {
      result = new SelectedEvidence("", List.of());
    } else {
      List<AiChatKnowledgeRetrievalService.EvidenceItem> chosen =
          pickTopItemsByScore(items, budgetChars);
      result = chosen.isEmpty() ? new SelectedEvidence("", List.of()) : formatSelected(chosen);
    }
    return result;
  }

  private static List<AiChatKnowledgeRetrievalService.EvidenceItem> pickTopItemsByScore(
      List<AiChatKnowledgeRetrievalService.EvidenceItem> items, int budgetChars) {
    List<AiChatKnowledgeRetrievalService.EvidenceItem> ranked = new ArrayList<>(items);
    ranked.sort(
        Comparator.comparingDouble(
                (AiChatKnowledgeRetrievalService.EvidenceItem item) ->
                    item.source().relevanceScore() == null ? 0.0D : item.source().relevanceScore())
            .reversed()
            .thenComparingInt(
                item -> item.kind() == AiChatKnowledgeRetrievalService.SourceKind.KNOWLEDGE ? 0 : 1)
            .thenComparingInt(AiChatKnowledgeRetrievalService.EvidenceItem::originalNumber));
    List<AiChatKnowledgeRetrievalService.EvidenceItem> chosen = new ArrayList<>();
    int currentCost = 0;
    boolean hasKnowledge = false;
    boolean hasBusiness = false;
    for (AiChatKnowledgeRetrievalService.EvidenceItem candidate : ranked) {
      int headerDelta = headerCostDelta(candidate.kind(), hasKnowledge, hasBusiness);
      int itemCost = 6 + candidate.bodyText().length() + headerDelta;
      if (currentCost + itemCost <= budgetChars) {
        chosen.add(candidate);
        currentCost += itemCost;
        hasKnowledge |= candidate.kind() == AiChatKnowledgeRetrievalService.SourceKind.KNOWLEDGE;
        hasBusiness |= candidate.kind() == AiChatKnowledgeRetrievalService.SourceKind.BUSINESS;
      } else if (chosen.isEmpty() && budgetChars >= headerDelta + MIN_SINGLE_EVIDENCE_CHARS) {
        chosen.add(truncateCandidate(candidate, budgetChars - headerDelta - 8));
        break;
      }
    }
    return chosen;
  }

  private static int headerCostDelta(
      AiChatKnowledgeRetrievalService.SourceKind kind, boolean hasKnowledge, boolean hasBusiness) {
    int delta = 0;
    if (kind == AiChatKnowledgeRetrievalService.SourceKind.KNOWLEDGE && !hasKnowledge) {
      delta = KNOWLEDGE_HEADER.length();
    } else if (kind == AiChatKnowledgeRetrievalService.SourceKind.BUSINESS && !hasBusiness) {
      delta = (hasKnowledge ? 2 : 0) + BUSINESS_HEADER.length();
    }
    return delta;
  }

  private static AiChatKnowledgeRetrievalService.EvidenceItem truncateCandidate(
      AiChatKnowledgeRetrievalService.EvidenceItem candidate, int maxBodyChars) {
    int allowBody = Math.max(20, maxBodyChars);
    String truncatedBody =
        candidate.bodyText().length() > allowBody
            ? candidate.bodyText().substring(0, allowBody - 3) + "..."
            : candidate.bodyText();
    return new AiChatKnowledgeRetrievalService.EvidenceItem(
        candidate.kind(), candidate.originalNumber(), candidate.source(), truncatedBody);
  }

  private static SelectedEvidence formatSelected(
      List<AiChatKnowledgeRetrievalService.EvidenceItem> chosen) {
    chosen.sort(
        Comparator.comparingInt(
                (AiChatKnowledgeRetrievalService.EvidenceItem item) ->
                    item.kind() == AiChatKnowledgeRetrievalService.SourceKind.KNOWLEDGE ? 0 : 1)
            .thenComparingInt(AiChatKnowledgeRetrievalService.EvidenceItem::originalNumber));
    StringBuilder sb = new StringBuilder();
    List<SourceReference> renumberedSources = new ArrayList<>(chosen.size());
    int seq = 1;
    boolean wroteKnowledge = false;
    boolean wroteBusiness = false;
    for (AiChatKnowledgeRetrievalService.EvidenceItem item : chosen) {
      if (item.kind() == AiChatKnowledgeRetrievalService.SourceKind.KNOWLEDGE && !wroteKnowledge) {
        sb.append(KNOWLEDGE_HEADER);
        wroteKnowledge = true;
      } else if (item.kind() == AiChatKnowledgeRetrievalService.SourceKind.BUSINESS
          && !wroteBusiness) {
        if (wroteKnowledge) {
          sb.append("\n\n");
        }
        sb.append(BUSINESS_HEADER);
        wroteBusiness = true;
      }
      sb.append('[').append(seq).append("] ").append(item.bodyText()).append('\n');
      renumberedSources.add(item.source());
      seq++;
    }
    return new SelectedEvidence(sb.toString().trim(), List.copyOf(renumberedSources));
  }

  /** 校验送模上下文中的 [n] 编号与 SSE/历史 sources 列表严格一致；若仅有合成来源且无文本则跳过编号校验。 */
  static void verifyEvidenceConsistency(
      String retrievalContext,
      List<SourceReference> finalSources,
      AiChatKnowledgeRetrievalService.RetrievalOutcome rawOutcome) {
    boolean hasText =
        retrievalContext != null
            && !retrievalContext.isBlank()
            && (rawOutcome == null
                || (rawOutcome.context() != null && !rawOutcome.context().isBlank()));
    if (hasText) {
      Matcher matcher = CITATION_MARKER.matcher(retrievalContext);
      int count = 0;
      while (matcher.find()) {
        count++;
        int number = Integer.parseInt(matcher.group(1));
        if (number != count) {
          log.warn("检索引用编号与期望序号不一致: expected={}, actual={}", count, number);
        }
      }
      if (count > 0 && count != finalSources.size()) {
        log.warn("检索上下文引用数 {} 与 SSE sources 数量 {} 不一致", count, finalSources.size());
      }
    }
  }
}
