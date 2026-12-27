package com.slz.crm.server.ai;

import com.slz.crm.platform.contract.SourceReference;
import com.slz.crm.platform.contract.TokenUsageRecord;
import com.slz.crm.platform.contract.TokenUsageRecorder;
import com.slz.crm.platform.contract.TokenUsageType;
import com.slz.crm.platform.token.TokenBudgetService;
import com.slz.crm.server.properties.AiProperties;
import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.model.tool.DefaultToolCallingChatOptions;

/** 终态 Token 结算与预算触顶证据收尾协作类（无状态静态工具）。 */
final class AiChatBudgetFallbackSupport {

  private AiChatBudgetFallbackSupport() {}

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
        budgetService.settle(activeStream.getGenerationId(), record, recorder);
      } else if (recorder != null) {
        recorder.record(record);
      }
    } else if (budgetService != null) {
      if (success) {
        TokenUsageRecord missingUsage =
            new TokenUsageRecord(
                model, userIdRef, sessionIdStr, null, TokenUsageType.CHAT, null, null, null, true);
        budgetService.settle(activeStream.getGenerationId(), missingUsage, recorder);
      } else {
        budgetService.release(activeStream.getGenerationId());
      }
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

  static String buildEvidenceAnswer(AiStreamRegistry.ActiveStream activeStream) {
    AiChatStreamContext context = activeStream.getContext();
    List<String> toolSnippets =
        context == null || context.budget() == null
            ? List.of()
            : context.budget().toolEvidenceSnippets();
    List<SourceReference> sources = activeStream.getSources();
    String result = null;
    if (!toolSnippets.isEmpty() || (sources != null && !sources.isEmpty())) {
      StringBuilder builder = new StringBuilder("本轮执行已达到调用或时间上限，以下为已获取的参考结果：\n");
      for (String snippet : toolSnippets) {
        builder.append("- ").append(snippet).append('\n');
      }
      if (sources != null && !sources.isEmpty()) {
        for (int i = 0; i < sources.size() && i < 3; i++) {
          SourceReference src = sources.get(i);
          builder
              .append("- ")
              .append(src.filename() == null ? "参考资料" : src.filename())
              .append(" [")
              .append(i + 1)
              .append("]\n");
        }
      }
      result = builder.toString().trim();
    }
    return result;
  }

  static void cancelActiveTurnBudget(AiStreamRegistry.ActiveStream activeStream) {
    AiChatStreamContext context = activeStream.getContext();
    if (context != null && context.budget() != null) {
      context.budget().cancelAllActive();
    }
  }

  static Usage accumulatedUsage(AiStreamRegistry.ActiveStream activeStream) {
    AiChatStreamContext context = activeStream.getContext();
    return context == null || context.budget() == null
        ? null
        : context.budget().accumulatedUsageSnapshot();
  }

  static Duration[] resolveStepTimeouts(
      TurnExecutionBudget budget, AiProperties aiProperties, Duration fallbackTimeout) {
    Integer firstSeconds = aiProperties.getFirstTokenTimeoutSeconds();
    Integer idleSeconds = aiProperties.getIdleTimeoutSeconds();
    Duration firstTokenTimeout =
        firstSeconds != null && firstSeconds > 0
            ? Duration.ofSeconds(firstSeconds)
            : fallbackTimeout;
    Duration idleTimeout =
        idleSeconds != null && idleSeconds > 0 ? Duration.ofSeconds(idleSeconds) : fallbackTimeout;
    Duration totalRemaining =
        budget == null
            ? Duration.ofSeconds(resolveTotalTimeoutSeconds(aiProperties))
            : Duration.ofMillis(Math.max(1L, budget.remainingDeadlineMillis()));
    Duration effectiveFirst =
        firstTokenTimeout.compareTo(totalRemaining) <= 0 ? firstTokenTimeout : totalRemaining;
    Duration effectiveIdle =
        idleTimeout.compareTo(totalRemaining) <= 0 ? idleTimeout : totalRemaining;
    return new Duration[] {effectiveFirst, effectiveIdle, totalRemaining};
  }

  static long resolveTotalTimeoutSeconds(AiProperties aiProperties) {
    Integer total = aiProperties == null ? null : aiProperties.getTotalTimeoutSeconds();
    return total == null || total <= 0 ? 180L : total.longValue();
  }

  static void releaseTokenBudget(
      TokenBudgetService budgetService, AiStreamRegistry.ActiveStream activeStream) {
    if (budgetService != null && activeStream != null) {
      budgetService.release(activeStream.getGenerationId());
    }
  }

  static String lastUserMessage(List<Message> messages) {
    String result = "";
    if (messages != null) {
      for (int index = messages.size() - 1; index >= 0 && result.isEmpty(); index--) {
        Message message = messages.get(index);
        if (message instanceof UserMessage userMessage && userMessage.getText() != null) {
          result = userMessage.getText();
        }
      }
    }
    return result;
  }

  static void recordCancelledAndPersist(
      AiStreamRegistry.ActiveStream activeStream,
      AiChatStreamFinalizer finalizer,
      AiChatMetrics metrics) {
    cancelActiveTurnBudget(activeStream);
    metrics.recordCancelled(
        activeStream, finalizer.streamModel(activeStream), finalizer.streamFallback(activeStream));
    Usage usage = accumulatedUsage(activeStream);
    finalizer.persistInterrupted(activeStream, activeStream.getPartialAnswer().toString());
    finalizer.recordTokenUsage(activeStream, finalizer.streamModel(activeStream), usage, false);
  }

  static Map<String, Object> buildToolContext(
      AiStreamRegistry.ActiveStream activeStream, AiChatStreamContext context, Long sessionId) {
    Map<String, Object> toolContext = new HashMap<>();
    toolContext.put("sessionId", sessionId);
    toolContext.put("generationId", activeStream.getGenerationId());
    toolContext.put("budget", context.budget());
    toolContext.put("repairCounter", context.repairCounter());
    toolContext.put("references", context.referenceCollector());
    toolContext.put("user", context.currentUser());
    return toolContext;
  }

  static DefaultToolCallingChatOptions buildFallbackOptions(
      AiStreamRegistry.ActiveStream activeStream,
      AiChatStreamContext context,
      Long sessionId,
      String effectiveModel,
      boolean allowTools) {
    DefaultToolCallingChatOptions options = new DefaultToolCallingChatOptions();
    options.setModel(effectiveModel);
    if (allowTools && !context.toolCallbacks().isEmpty()) {
      options.setToolCallbacks(context.toolCallbacks());
      options.setToolContext(buildToolContext(activeStream, context, sessionId));
      options.setInternalToolExecutionEnabled(Boolean.FALSE);
    } else {
      options.setToolCallbacks(List.of());
    }
    return options;
  }

  static boolean isRetryableConnectionError(Throwable error) {
    Throwable current = error;
    boolean result = false;
    while (current != null && !result) {
      if (current instanceof IOException || current instanceof TimeoutException) {
        result = true;
      } else {
        String className = current.getClass().getName();
        String message = current.getMessage() == null ? "" : current.getMessage().toLowerCase();
        result =
            className.contains("WebClientRequestException")
                || className.contains("ConnectException")
                || message.contains("connection reset")
                || message.contains("connection refused")
                || message.contains("read timed out")
                || message.contains("connection prematurely closed");
      }
      current = current.getCause() == current ? null : current.getCause();
    }
    return result;
  }
}
