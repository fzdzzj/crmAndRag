package com.slz.crm.server.ai;

import com.slz.crm.platform.contract.TokenUsageRecord;
import com.slz.crm.platform.contract.TokenUsageRecorder;
import com.slz.crm.platform.contract.TokenUsageType;
import com.slz.crm.platform.token.TokenBudgetService;
import com.slz.crm.platform.token.TokenUsageRecorderImpl;
import org.springframework.ai.chat.metadata.Usage;

/** 终态 Token 结算、预留释放与单步用量提交协作类（无状态静态工具）。 */
final class AiChatTokenSettlementSupport {

  private static final int MAX_SETTLE_ATTEMPTS = 3;

  private AiChatTokenSettlementSupport() {}

  static void settleOrRecordUsage(
      AiStreamRegistry.ActiveStream activeStream,
      String model,
      Usage usage,
      boolean success,
      TokenUsageRecorder recorder,
      TokenBudgetService budgetService) {
    AiChatStreamContext context = activeStream.getContext();
    Long userId =
        context == null || context.currentUser() == null ? null : context.currentUser().getId();
    String userIdRef = userId == null ? "user:system" : "user:" + userId;
    String sessionIdStr = String.valueOf(activeStream.getSessionId());
    TokenUsageRecord record = buildUsageRecord(model, userIdRef, sessionIdStr, usage, success);
    if (record != null) {
      if (budgetService != null) {
        settleWithRetry(activeStream.getGenerationId(), record, recorder, budgetService);
      } else if (recorder != null) {
        recordWithRetry(record, recorder);
      }
    } else if (budgetService != null) {
      if (success) {
        TokenUsageRecord missingUsage =
            new TokenUsageRecord(
                model, userIdRef, sessionIdStr, null, TokenUsageType.CHAT, null, null, null, true);
        settleWithRetry(activeStream.getGenerationId(), missingUsage, recorder, budgetService);
      } else {
        budgetService.release(activeStream.getGenerationId());
      }
    }
  }

  private static void settleWithRetry(
      String generationId,
      TokenUsageRecord record,
      TokenUsageRecorder recorder,
      TokenBudgetService budgetService) {
    for (int attempt = 0; attempt < MAX_SETTLE_ATTEMPTS; attempt++) {
      if (budgetService.settle(generationId, record, recorder)) {
        return;
      }
    }
  }

  private static void recordWithRetry(TokenUsageRecord record, TokenUsageRecorder recorder) {
    if (recorder instanceof TokenUsageRecorderImpl impl) {
      for (int attempt = 0; attempt < MAX_SETTLE_ATTEMPTS; attempt++) {
        if (impl.tryRecord(record)) {
          return;
        }
      }
    } else {
      recorder.record(record);
    }
  }

  private static TokenUsageRecord buildUsageRecord(
      String model, String userIdRef, String sessionIdStr, Usage usage, boolean success) {
    TokenUsageRecord record = null;
    if (usage != null) {
      long promptTokens = usage.getPromptTokens() == null ? 0 : usage.getPromptTokens();
      long completionTokens = usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens();
      long totalTokens =
          usage.getTotalTokens() == null ? promptTokens + completionTokens : usage.getTotalTokens();
      if (promptTokens > 0 || completionTokens > 0 || totalTokens > 0) {
        record =
            new TokenUsageRecord(
                model,
                userIdRef,
                sessionIdStr,
                null,
                TokenUsageType.CHAT,
                promptTokens,
                completionTokens,
                totalTokens,
                success);
      }
    }
    return record;
  }

  static void commitActiveStepUsage(AiStreamRegistry.ActiveStream activeStream) {
    AiChatStreamContext context = activeStream == null ? null : activeStream.getContext();
    if (context != null && context.budget() != null) {
      context.budget().commitStepUsage(null, null);
    }
  }

  static Usage accumulatedUsage(AiStreamRegistry.ActiveStream activeStream) {
    AiChatStreamContext context = activeStream.getContext();
    return context == null || context.budget() == null
        ? null
        : context.budget().accumulatedUsageSnapshot();
  }

  static Usage resolveTerminalUsage(
      AiStreamRegistry.ActiveStream activeStream, Usage[] usageHolder) {
    Usage accumulated = accumulatedUsage(activeStream);
    Usage fallbackUsage = usageHolder != null && usageHolder.length > 0 ? usageHolder[0] : null;
    return accumulated != null ? accumulated : fallbackUsage;
  }

  static void releaseTokenBudget(
      TokenBudgetService budgetService, AiStreamRegistry.ActiveStream activeStream) {
    if (budgetService != null && activeStream != null) {
      budgetService.release(activeStream.getGenerationId());
    }
  }

  static void recordCancelledAndPersist(
      AiStreamRegistry.ActiveStream activeStream,
      AiChatStreamFinalizer finalizer,
      AiChatMetrics metrics) {
    AiChatBudgetFallbackSupport.cancelActiveTurnBudget(activeStream);
    metrics.recordCancelled(
        activeStream, finalizer.streamModel(activeStream), finalizer.streamFallback(activeStream));
    Usage usage = accumulatedUsage(activeStream);
    finalizer.persistInterrupted(activeStream, activeStream.getPartialAnswer().toString());
    finalizer.recordTokenUsage(activeStream, finalizer.streamModel(activeStream), usage, false);
  }
}
