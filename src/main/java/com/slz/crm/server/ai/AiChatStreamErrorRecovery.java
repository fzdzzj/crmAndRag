package com.slz.crm.server.ai;

import com.slz.crm.platform.contract.SourceReference;
import com.slz.crm.server.properties.AiProperties;
import java.util.List;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.metadata.Usage;
import reactor.core.scheduler.Schedulers;

/** SSE 流错误处置协作类：协调连接重试（零输出限 2 次）、备用模型降级、静态兜底及用户取消/断连清理。 */
@Slf4j
class AiChatStreamErrorRecovery {

  /** 重新订阅回调：重试/降级都回到 AiChatStreamLifecycle.subscribe 入口。 */
  @FunctionalInterface
  interface StreamResubscriber {
    void resubscribe(AiStreamRegistry.ActiveStream activeStream, AiChatStreamContext context);
  }

  private final AiChatStreamFinalizer finalizer;
  private final AiProperties aiProperties;
  private final AiStreamRegistry aiStreamRegistry;
  private final AiChatMetrics metrics;
  private final StreamResubscriber resubscriber;

  AiChatStreamErrorRecovery(
      AiChatStreamFinalizer finalizer,
      AiProperties aiProperties,
      AiStreamRegistry aiStreamRegistry,
      AiChatMetrics metrics,
      StreamResubscriber resubscriber) {
    this.finalizer = finalizer;
    this.aiProperties = aiProperties;
    this.aiStreamRegistry = aiStreamRegistry;
    this.metrics = metrics;
    this.resubscriber = resubscriber;
  }

  /** 处理模型流错误，必要时降级备用模型。 */
  public void handleStreamError(
      AiStreamRegistry.ActiveStream activeStream, String effectiveModel, Throwable error) {
    Long sessionId = activeStream.getSessionId();
    log.error("AI chat stream error, sessionId={}, model={}", sessionId, effectiveModel, error);
    String fallbackModel = aiProperties.getFallbackModel();
    boolean handled = finalizer.shouldAbort(activeStream);
    if (handled) {
      finalizer.finishSuperseded(activeStream);
    } else if (activeStream.getContext() != null
        && activeStream.getContext().budget() != null
        && activeStream.getContext().budget().isDeadlineExpired()) {
      handleBudgetExhausted(activeStream, effectiveModel);
    } else {
      handled = scheduleConnectionRetry(activeStream, error);
      if (!handled) {
        handled = tryFallbackModel(activeStream, fallbackModel);
      }
      if (!handled) {
        finalizeWithExistingOrFallback(activeStream, effectiveModel, false);
      }
    }
  }

  /** 单轮执行预算（时间/模型次数/工具次数）触顶收尾：有已有输出或证据时基于已有结果收尾，否则复用静态兜底语义。 */
  void handleBudgetExhausted(AiStreamRegistry.ActiveStream activeStream, String effectiveModel) {
    if (finalizer.shouldAbort(activeStream)) {
      finalizer.finishSuperseded(activeStream);
    } else {
      finalizeWithExistingOrFallback(activeStream, effectiveModel, true);
    }
  }

  private void finalizeWithExistingOrFallback(
      AiStreamRegistry.ActiveStream activeStream, String effectiveModel, boolean budgetLimitHit) {
    Long sessionId = activeStream.getSessionId();
    try {
      if (activeStream.tryMarkFinished()) {
        AiChatBudgetFallbackSupport.cancelActiveTurnBudget(activeStream);
        finalizer.disposeSubscription(activeStream);
        Usage usage = AiChatTokenSettlementSupport.accumulatedUsage(activeStream);
        try {
          String answer = activeStream.getPartialAnswer().toString();
          if (!answer.isBlank()) {
            metrics.recordFailed(
                activeStream, effectiveModel, activeStream.getContext().fallback());
            finalizer.persistInterrupted(activeStream, answer);
            finalizer.recordTokenUsage(activeStream, effectiveModel, usage, false);
            finalizer.sendBufferedEvent(
                activeStream, "done", eventWriter().toDoneJson(String.valueOf(sessionId), usage));
          } else {
            String evidenceAnswer = AiChatBudgetFallbackSupport.buildEvidenceAnswer(activeStream);
            if (evidenceAnswer != null) {
              metrics.recordCompleted(
                  activeStream, effectiveModel, activeStream.getContext().fallback());
              emitEvidenceAnswer(activeStream, effectiveModel, evidenceAnswer, usage);
            } else {
              metrics.recordFailed(
                  activeStream, effectiveModel, activeStream.getContext().fallback());
              emitStaticFallback(activeStream, sessionId, effectiveModel, usage, budgetLimitHit);
            }
          }
        } finally {
          finalizer.completeEmitter(activeStream);
        }
      }
    } finally {
      aiStreamRegistry.remove(sessionId, activeStream);
    }
  }

  private void emitStaticFallback(
      AiStreamRegistry.ActiveStream activeStream,
      Long sessionId,
      String effectiveModel,
      Usage usage,
      boolean budgetLimitHit) {
    String staticMessage =
        budgetLimitHit
            ? "本轮处理已达到执行上限，暂未能生成完整答复，请缩小问题范围后重试。"
            : (aiProperties.getStaticFallbackMessage() == null
                ? "AI 服务暂时不可用，请稍后再试"
                : aiProperties.getStaticFallbackMessage());
    finalizer.persistFallbackMessage(activeStream, staticMessage);
    finalizer.recordTokenUsage(activeStream, effectiveModel, usage, false);
    if (finalizer.sendBufferedEvent(
        activeStream, "delta", eventWriter().toDeltaJson(staticMessage))) {
      finalizer.sendBufferedEvent(
          activeStream, "done", eventWriter().toDoneJson(String.valueOf(sessionId), usage));
    }
  }

  private void emitEvidenceAnswer(
      AiStreamRegistry.ActiveStream activeStream,
      String effectiveModel,
      String evidenceAnswer,
      Usage usage) {
    Long sessionId = activeStream.getSessionId();
    List<SourceReference> sources = activeStream.getSources();
    List<AiReferenceCollector.Reference> references =
        activeStream.getContext() == null
            ? List.of()
            : activeStream.getContext().referenceCollector().getReferences();
    List<Integer> citations = finalizer.extractCitations(evidenceAnswer, sources);
    activeStream.getPartialAnswer().append(evidenceAnswer);
    finalizer.persistBudgetExhaustedEvidence(
        activeStream, effectiveModel, evidenceAnswer, usage, references, sources, citations);
    finalizer.recordTokenUsage(activeStream, effectiveModel, usage, true);
    if (finalizer.sendBufferedEvent(
        activeStream, "delta", eventWriter().toDeltaJson(evidenceAnswer))) {
      boolean referencesOk =
          references.isEmpty()
              || finalizer.sendBufferedEvent(
                  activeStream,
                  "references",
                  eventWriter().toReferencesJson(references, citations));
      if (referencesOk) {
        finalizer.sendBufferedEvent(
            activeStream, "done", eventWriter().toDoneJson(String.valueOf(sessionId), usage));
      }
    }
  }

  /** 主模型零输出且未进入兼容路径时切换备用模型；受同一单轮预算约束，返回是否已接管处理。 */
  private boolean tryFallbackModel(
      AiStreamRegistry.ActiveStream activeStream, String fallbackModel) {
    boolean result;
    AiChatStreamContext context = activeStream.getContext();
    boolean budgetAllows =
        context == null || context.budget() == null || context.budget().canFallback();
    if (activeStream.isFinished()
        || !budgetAllows
        || context.fallback()
        || context.modelOverride() != null
        || activeStream.getPartialAnswer().length() != 0
        || fallbackModel == null
        || fallbackModel.isBlank()) {
      result = false;
    } else {
      log.warn("主模型失败，切换备用模型: {}, sessionId={}", fallbackModel, activeStream.getSessionId());
      AiChatTokenSettlementSupport.commitActiveStepUsage(activeStream);
      resubscriber.resubscribe(activeStream, context.forFallback(fallbackModel));
      result = true;
    }
    return result;
  }

  /** 零输出且连接型异常时同模型重试，最多 2 次且受同一单轮预算约束；有部分内容后不再重试，避免重复回答。 */
  private boolean scheduleConnectionRetry(
      AiStreamRegistry.ActiveStream activeStream, Throwable error) {
    AiChatStreamContext context = activeStream.getContext();
    boolean budgetAllows =
        context != null && (context.budget() == null || context.budget().canFallback());
    boolean result;
    if (activeStream.isFinished()
        || !budgetAllows
        || activeStream.getPartialAnswer().length() > 0
        || context.connectionRetry() >= 2
        || !AiChatBudgetFallbackSupport.isRetryableConnectionError(error)) {
      result = false;
    } else {
      long baseDelay =
          aiProperties.getConnectionRetryBaseDelayMillis() == null
              ? 500L
              : aiProperties.getConnectionRetryBaseDelayMillis();
      long delayMillis = baseDelay * (1L << context.connectionRetry());
      if (context.budget() != null && delayMillis >= context.budget().remainingDeadlineMillis()) {
        result = false;
      } else {
        log.warn(
            "模型零输出且连接型失败，安排同模型重试: sessionId={}, retry={}, delayMs={}",
            activeStream.getSessionId(),
            context.connectionRetry() + 1,
            delayMillis);
        AiChatTokenSettlementSupport.commitActiveStepUsage(activeStream);
        Schedulers.parallel()
            .schedule(
                () -> {
                  if (finalizer.shouldAbort(activeStream)) {
                    finalizer.finishSuperseded(activeStream);
                    return;
                  }
                  resubscriber.resubscribe(
                      activeStream, activeStream.getContext().forConnectionRetry());
                },
                delayMillis,
                TimeUnit.MILLISECONDS);
        result = true;
      }
    }
    return result;
  }

  private AiChatSseEventWriter eventWriter() {
    return finalizer.eventWriter();
  }

  /** 流被取消（客户端断开）时的收尾：标记结束后按中断口径落库并清理注册表。 */
  void handleStreamCancelled(AiStreamRegistry.ActiveStream activeStream, Long sessionId) {
    try {
      if (activeStream.tryMarkFinished()) {
        AiChatTokenSettlementSupport.recordCancelledAndPersist(activeStream, finalizer, metrics);
      }
    } finally {
      aiStreamRegistry.remove(sessionId, activeStream);
    }
  }

  /**
   * 用户取消或接管旧流。
   *
   * @return 是否执行了取消
   */
  boolean cancel(AiStreamRegistry.ActiveStream activeStream, Long sessionId) {
    boolean result;
    if (activeStream == null || activeStream.isFinished()) {
      result = false;
    } else {
      try {
        if (activeStream.tryMarkFinished()) {
          AiChatTokenSettlementSupport.recordCancelledAndPersist(activeStream, finalizer, metrics);
        }
        finalizer.disposeSubscription(activeStream);
        try {
          // 终态 CAS 已占位，dispose 触发的 doOnCancel 不会重复保存。
          finalizer.sendBufferedEvent(
              activeStream, "stopped", finalizer.eventWriter().toStoppedJson("CANCELLED"));
        } finally {
          finalizer.completeEmitter(activeStream);
        }
      } finally {
        aiStreamRegistry.remove(sessionId, activeStream);
      }
      result = true;
    }
    return result;
  }

  /** 客户端断开或超时兜底清理。 */
  void cleanup(AiStreamRegistry.ActiveStream activeStream, String reason) {
    if (activeStream.tryMarkFinished()) {
      cleanupClaimed(activeStream, reason);
    }
  }

  /** 调用方已在连接切换的同步边界内认领终态，执行唯一一次断开收尾。 */
  void cleanupClaimed(AiStreamRegistry.ActiveStream activeStream, String reason) {
    try {
      finalizer.disposeSubscription(activeStream);
      AiChatTokenSettlementSupport.recordCancelledAndPersist(activeStream, finalizer, metrics);
      log.info("SSE 连接断开兜底清理, sessionId={}, reason={}", activeStream.getSessionId(), reason);
    } finally {
      aiStreamRegistry.remove(activeStream.getSessionId(), activeStream);
    }
  }
}
