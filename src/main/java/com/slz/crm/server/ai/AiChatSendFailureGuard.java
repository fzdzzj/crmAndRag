package com.slz.crm.server.ai;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** SSE 写出失败的归属核验与终态认领；成功的认领者执行唯一一次发送失败清理。 */
@Slf4j
final class AiChatSendFailureGuard {

  private final AiChatStreamFinalizer finalizer;
  private final AiChatMetrics metrics;
  private final AiStreamRegistry registry;

  AiChatSendFailureGuard(
      AiChatStreamFinalizer finalizer, AiChatMetrics metrics, AiStreamRegistry registry) {
    this.finalizer = finalizer;
    this.metrics = metrics;
    this.registry = registry;
  }

  boolean sendBufferedEvent(
      AiChatSseEventWriter eventWriter,
      AiStreamRegistry.ActiveStream activeStream,
      String event,
      String data) {
    boolean sent = eventWriter.sendBufferedEvent(activeStream, event, data);
    boolean accepted = sent;
    if (!sent) {
      AiChatSseEventWriter.BufferedSendFailure failure = eventWriter.takeBufferedSendFailure();
      SseEmitter failedEmitter = failure == null ? activeStream.getEmitter() : failure.emitter();
      String failedEventId = failure == null ? null : failure.eventId();
      accepted = handle(activeStream, failedEmitter, failedEventId);
    }
    return accepted;
  }

  /**
   * @return true 表示失败来自已被替换的 emitter，失败帧留在缓冲中供新连接重放
   */
  boolean handle(
      AiStreamRegistry.ActiveStream activeStream, SseEmitter failedEmitter, String failedEventId) {
    boolean stale;
    boolean claimed = false;
    synchronized (activeStream) {
      stale = failedEmitter != null && activeStream.getEmitter() != failedEmitter;
      // 已被替换的连接无权修改缓冲或流状态；成功重放时由 writer.resume 提交待判定帧。
      if (!stale) {
        claimed = activeStream.tryMarkFinished();
        if (failedEventId != null) {
          activeStream.getEventBuffer().remove(failedEventId);
        }
      }
    }
    if (!stale && claimed) {
      String model = finalizer.streamModel(activeStream);
      metrics.recordFailed(activeStream, model, finalizer.streamFallback(activeStream));
      log.info("SSE 发送失败，停止模型流, sessionId={}", activeStream.getSessionId());
      AiChatBudgetFallbackSupport.cancelActiveTurnBudget(activeStream);
      Usage usage = AiChatTokenSettlementSupport.accumulatedUsage(activeStream);
      finalizer.recordTokenUsage(activeStream, model, usage, false);
      finalizer.disposeSubscription(activeStream);
      registry.remove(activeStream.getSessionId(), activeStream);
    }
    return stale;
  }

  void handleClaimedTerminalSendFailure(
      AiStreamRegistry.ActiveStream activeStream,
      String effectiveModel,
      boolean fallback,
      Usage[] usageHolder) {
    metrics.recordFailed(activeStream, effectiveModel, fallback);
    AiChatBudgetFallbackSupport.cancelActiveTurnBudget(activeStream);
    Usage usage = AiChatTokenSettlementSupport.resolveTerminalUsage(activeStream, usageHolder);
    finalizer.recordTokenUsage(activeStream, effectiveModel, usage, false);
  }
}
