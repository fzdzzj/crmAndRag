package com.slz.crm.server.ai;

import com.slz.crm.common.enumeration.DataScopeLevel;
import com.slz.crm.knowledge.retrieval.TokenEstimator;
import com.slz.crm.platform.contract.SourceReference;
import com.slz.crm.platform.contract.UserContext;
import com.slz.crm.pojo.ao.RoleAO;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;

/**
 * 最终上下文预算分配器与送模/SSE/引用一致性守卫。
 *
 * <p>在图片上下文、记忆、历史问答与知识/业务双源检索全部装配后执行最终预算裁决，具体证据裁剪委托 {@link RetrievalEvidenceBudgetSupport}。
 */
public final class FinalContextAssembler {

  private FinalContextAssembler() {}

  /** 最终装配产物：可直接送模的消息序列、对齐后的来源清单以及估算输入 token。 */
  public record AssembledContext(
      List<Message> messages,
      List<SourceReference> finalSources,
      String finalRetrievalContext,
      int estimatedInputTokens) {}

  /** 执行装配后统一预算分配与一致性校验。 */
  public static AssembledContext assemble(
      AiChatPromptService promptService,
      Long sessionId,
      AiChatPromptService.PreparedTurn prepared,
      Optional<AiChatImageUnderstandingService.UnderstandingContext> imageContext,
      AiChatKnowledgeRetrievalService.RetrievalOutcome retrieval) {
    int maxChars = Math.max(256, promptService.getPromptMaxChars());
    String rawRetrievalContext = retrieval == null ? null : retrieval.context();
    AiChatPromptService.PreparedMessages initialBuilt =
        promptService.buildMessages(sessionId, prepared, rawRetrievalContext);
    List<Message> messages = new ArrayList<>(initialBuilt.messages());

    String imagePrompt = resolveImagePrompt(imageContext);
    appendImagePrompt(messages, imagePrompt);
    int retrievalMsgIndex =
        appendRetrievalIfUninjected(messages, initialBuilt, rawRetrievalContext, imagePrompt);

    trimCompleteHistoryTurns(messages, countLeadingSystemMessages(messages), maxChars);

    List<SourceReference> finalSources =
        retrieval == null ? List.of() : List.copyOf(retrieval.sources());
    String finalRetrievalContext = rawRetrievalContext;

    int totalChars = sumChars(messages);
    List<AiChatKnowledgeRetrievalService.EvidenceItem> evidenceItems =
        AiChatKnowledgeRetrievalService.parseEvidenceItems(retrieval);
    if (totalChars > maxChars && !evidenceItems.isEmpty()) {
      int existingRetrievalChars = rawRetrievalContext == null ? 0 : rawRetrievalContext.length();
      int availableRetrievalBudget =
          Math.max(0, maxChars - Math.max(0, totalChars - existingRetrievalChars));
      RetrievalEvidenceBudgetSupport.SelectedEvidence selected =
          RetrievalEvidenceBudgetSupport.selectTopEvidenceWithinBudget(
              evidenceItems, availableRetrievalBudget);
      finalSources = selected.sources();
      finalRetrievalContext = selected.context();
      messages =
          applyTrimmedRetrieval(
              promptService,
              sessionId,
              prepared,
              initialBuilt,
              messages,
              imagePrompt,
              retrievalMsgIndex,
              finalRetrievalContext,
              maxChars);
    }

    RetrievalEvidenceBudgetSupport.verifyEvidenceConsistency(
        finalRetrievalContext, finalSources, retrieval);
    return new AssembledContext(
        List.copyOf(messages),
        finalSources,
        finalRetrievalContext,
        estimateMessagesTokens(messages));
  }

  private static String resolveImagePrompt(
      Optional<AiChatImageUnderstandingService.UnderstandingContext> imageContext) {
    return imageContext != null && imageContext.isPresent()
        ? toImageContextPrompt(imageContext.get())
        : null;
  }

  private static void appendImagePrompt(List<Message> messages, String imagePrompt) {
    if (imagePrompt != null && !imagePrompt.isBlank()) {
      messages.add(messages.isEmpty() ? 0 : 1, new SystemMessage(imagePrompt));
    }
  }

  private static int appendRetrievalIfUninjected(
      List<Message> messages,
      AiChatPromptService.PreparedMessages built,
      String rawRetrievalContext,
      String imagePrompt) {
    int retrievalMsgIndex = -1;
    if (!built.retrievalContextInjected()
        && rawRetrievalContext != null
        && !rawRetrievalContext.isBlank()) {
      retrievalMsgIndex = Math.min(imagePrompt != null ? 2 : 1, messages.size());
      messages.add(retrievalMsgIndex, new SystemMessage(rawRetrievalContext));
    }
    return retrievalMsgIndex;
  }

  private static List<Message> applyTrimmedRetrieval(
      AiChatPromptService promptService,
      Long sessionId,
      AiChatPromptService.PreparedTurn prepared,
      AiChatPromptService.PreparedMessages initialBuilt,
      List<Message> currentMessages,
      String imagePrompt,
      int retrievalMsgIndex,
      String finalRetrievalContext,
      int maxChars) {
    List<Message> result = currentMessages;
    if (initialBuilt.retrievalContextInjected()) {
      AiChatPromptService.PreparedMessages rebuilt =
          promptService.buildMessages(sessionId, prepared, finalRetrievalContext);
      result = new ArrayList<>(rebuilt.messages());
      appendImagePrompt(result, imagePrompt);
      trimCompleteHistoryTurns(result, countLeadingSystemMessages(result), maxChars);
    } else if (retrievalMsgIndex >= 0 && retrievalMsgIndex < result.size()) {
      if (finalRetrievalContext == null || finalRetrievalContext.isBlank()) {
        result.remove(retrievalMsgIndex);
      } else {
        result.set(retrievalMsgIndex, new SystemMessage(finalRetrievalContext));
      }
    }
    return result;
  }

  /** 按完整问答对（UserMessage + AssistantMessage）从最旧整轮裁剪历史，绝不拆散单轮问答或损伤受保护消息。 */
  static void trimCompleteHistoryTurns(
      List<Message> messages, int prefixSystemCount, int maxChars) {
    int totalChars = sumChars(messages);
    while (totalChars > maxChars && messages.size() > prefixSystemCount + 1) {
      int lastHistoryIdx = messages.size() - 2;
      if (prefixSystemCount > lastHistoryIdx) {
        break;
      }
      int removeCount =
          (prefixSystemCount + 1 <= lastHistoryIdx
                  && messages.get(prefixSystemCount) instanceof UserMessage
                  && messages.get(prefixSystemCount + 1) instanceof AssistantMessage)
              ? 2
              : 1;
      for (int i = 0; i < removeCount && messages.size() > prefixSystemCount + 1; i++) {
        String text = messages.remove(prefixSystemCount).getText();
        totalChars -= text == null ? 0 : text.length();
      }
    }
  }

  /** 估算最终送模消息序列的总输入 token（供 TokenBudgetService 送模前原子预留使用）。 */
  public static int estimateMessagesTokens(List<Message> messages) {
    int total = 0;
    if (messages != null) {
      for (Message message : messages) {
        total += 4 + TokenEstimator.estimate(message == null ? null : message.getText());
      }
    }
    return total;
  }

  private static int countLeadingSystemMessages(List<Message> messages) {
    int count = 0;
    int maxPrefix = Math.max(0, messages.size() - 1);
    while (count < maxPrefix && messages.get(count) instanceof SystemMessage) {
      count++;
    }
    return count;
  }

  private static int sumChars(List<Message> messages) {
    int sum = 0;
    for (Message message : messages) {
      if (message != null && message.getText() != null) {
        sum += message.getText().length();
      }
    }
    return sum;
  }

  /** 图片资料块恒定注入；KB 开关不影响图片理解。 */
  public static String toImageContextPrompt(
      AiChatImageUnderstandingService.UnderstandingContext context) {
    StringBuilder prompt = new StringBuilder(128);
    prompt.append("【图片资料】");
    if (context.ocrText() != null && !context.ocrText().isBlank()) {
      prompt.append("\nOCR：").append(context.ocrText().trim());
    }
    if (context.imageSummary() != null && !context.imageSummary().isBlank()) {
      prompt.append("\n图片摘要：").append(context.imageSummary().trim());
    }
    if (context.keyEntities() != null && !context.keyEntities().isEmpty()) {
      prompt.append("\n关键实体：").append(String.join("、", context.keyEntities()));
    }
    if (context.focusedSummary() != null && !context.focusedSummary().isBlank()) {
      prompt.append("\n问题聚焦：").append(context.focusedSummary().trim());
    }
    return prompt.toString();
  }

  /** 构建业务检索所需的用户身份快照，任一核心字段缺失返回 null 走纯知识库降级。 */
  public static UserContext toUserContext(RoleAO user) {
    UserContext result;
    if (user == null
        || user.getId() == null
        || user.getId() <= 0
        || user.getRoleId() == null
        || user.getRoleId() <= 0
        || user.getDeptId() == null
        || user.getDeptId() <= 0) {
      result = null;
    } else {
      result =
          new UserContext(
              user.getId(), user.getRoleId(), user.getDeptId(), DataScopeLevel.NONE, null);
    }
    return result;
  }
}
