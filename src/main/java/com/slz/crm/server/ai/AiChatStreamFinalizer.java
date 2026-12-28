package com.slz.crm.server.ai;

import com.slz.crm.platform.contract.SourceReference;
import com.slz.crm.platform.contract.TokenUsageRecorder;
import com.slz.crm.platform.token.TokenBudgetService;
import java.util.List;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** SSE 流终态收尾与活跃流状态协作类：处理正常收尾落库/计量/done 事件、发送失败清理、取消与断连兜底；记忆加工与 usage 上报按需惰性读取。 */
@Slf4j
class AiChatStreamFinalizer {

  private final AiChatSseEventWriter eventWriter;
  private final AiAssistantMessageStore assistantMessageStore;
  private final AiStreamRegistry aiStreamRegistry;
  private final AiChatMetrics metrics;
  private final AiChatPromptService promptService;
  private final Supplier<AiMemoryOrchestrator> memoryOrchestratorSupplier;
  private final Supplier<TokenUsageRecorder> tokenUsageRecorderSupplier;
  private final Supplier<TokenBudgetService> tokenBudgetServiceSupplier;
  private final Supplier<SelfRagReflector> reflectorSupplier;

  /** 引用对齐阈值（fix-citation-threshold-config 任务 1.2）：每次收尾实时解析，运营改配置即热生效。 */
  private final Supplier<CitationThresholds> citationThresholdsSupplier;

  private final String modelName;
  private final AiChatSendFailureGuard sendFailureGuard;

  AiChatStreamFinalizer(
      AiChatSseEventWriter eventWriter,
      AiAssistantMessageStore assistantMessageStore,
      AiStreamRegistry aiStreamRegistry,
      AiChatMetrics metrics,
      AiChatPromptService promptService,
      Supplier<AiMemoryOrchestrator> memoryOrchestratorSupplier,
      Supplier<TokenUsageRecorder> tokenUsageRecorderSupplier,
      Supplier<SelfRagReflector> reflectorSupplier,
      Supplier<CitationThresholds> citationThresholdsSupplier,
      String modelName) {
    this(
        eventWriter,
        assistantMessageStore,
        aiStreamRegistry,
        metrics,
        promptService,
        memoryOrchestratorSupplier,
        tokenUsageRecorderSupplier,
        () -> null,
        reflectorSupplier,
        citationThresholdsSupplier,
        modelName);
  }

  AiChatStreamFinalizer(
      AiChatSseEventWriter eventWriter,
      AiAssistantMessageStore assistantMessageStore,
      AiStreamRegistry aiStreamRegistry,
      AiChatMetrics metrics,
      AiChatPromptService promptService,
      Supplier<AiMemoryOrchestrator> memoryOrchestratorSupplier,
      Supplier<TokenUsageRecorder> tokenUsageRecorderSupplier,
      Supplier<TokenBudgetService> tokenBudgetServiceSupplier,
      Supplier<SelfRagReflector> reflectorSupplier,
      Supplier<CitationThresholds> citationThresholdsSupplier,
      String modelName) {
    this.eventWriter = eventWriter;
    this.assistantMessageStore = assistantMessageStore;
    this.aiStreamRegistry = aiStreamRegistry;
    this.metrics = metrics;
    this.promptService = promptService;
    this.memoryOrchestratorSupplier = memoryOrchestratorSupplier;
    this.tokenUsageRecorderSupplier = tokenUsageRecorderSupplier;
    this.tokenBudgetServiceSupplier =
        tokenBudgetServiceSupplier == null ? () -> null : tokenBudgetServiceSupplier;
    this.reflectorSupplier = reflectorSupplier;
    this.citationThresholdsSupplier =
        citationThresholdsSupplier == null
            ? CitationThresholds::defaults
            : citationThresholdsSupplier;
    this.modelName = modelName;
    this.sendFailureGuard = new AiChatSendFailureGuard(this, metrics, aiStreamRegistry);
  }

  AiChatStreamFinalizer(
      AiChatSseEventWriter eventWriter,
      AiAssistantMessageStore assistantMessageStore,
      AiStreamRegistry aiStreamRegistry,
      AiChatMetrics metrics,
      AiChatPromptService promptService,
      Supplier<AiMemoryOrchestrator> memoryOrchestratorSupplier,
      Supplier<TokenUsageRecorder> tokenUsageRecorderSupplier,
      String modelName) {
    this(
        eventWriter,
        assistantMessageStore,
        aiStreamRegistry,
        metrics,
        promptService,
        memoryOrchestratorSupplier,
        tokenUsageRecorderSupplier,
        () -> null,
        CitationThresholds::defaults,
        modelName);
  }

  /** 事件写出器包内访问器（块处理协作类拼 payload 时使用）。 */
  AiChatSseEventWriter eventWriter() {
    return eventWriter;
  }

  boolean sendBufferedEvent(AiStreamRegistry.ActiveStream activeStream, String event, String data) {
    return sendFailureGuard.sendBufferedEvent(eventWriter, activeStream, event, data);
  }

  /** 起始事件写失败已由守卫认领终态：保留 generation 供 Last-Event-ID 终态重放，并删除空占位消息与释放预留额度。 */
  void finishInitialWriteFailure(AiStreamRegistry.ActiveStream activeStream) {
    if (activeStream.isFinished()) {
      AiChatTokenSettlementSupport.releaseTokenBudget(
          tokenBudgetServiceSupplier.get(), activeStream);
      aiStreamRegistry.retainForTerminalReplay(activeStream);
      assistantMessageStore.deleteIfEmpty(activeStream.getAssistantMessageId());
    }
  }

  /** 发送 SSE comment 心跳；失败清理活跃流。 */
  void sendHeartbeat(AiStreamRegistry.ActiveStream activeStream) {
    SseEmitter emitter;
    synchronized (activeStream) {
      if (activeStream.isFinished()) {
        return;
      }
      emitter = activeStream.getEmitter();
    }
    metrics.recordHeartbeat();
    if (!eventWriter.sendHeartbeat(emitter)) {
      sendFailureGuard.handle(activeStream, emitter, null);
    }
  }

  @SuppressWarnings("PMD.AvoidCatchingGenericException") // SSE关闭边界：旧连接断开按已断处理不抛
  void completeEmitter(AiStreamRegistry.ActiveStream activeStream) {
    try {
      activeStream.getEmitter().complete();
    } catch (RuntimeException exception) {
      log.warn("SSE complete failed, sessionId={}", activeStream.getSessionId(), exception);
    }
  }

  boolean shouldAbort(AiStreamRegistry.ActiveStream activeStream) {
    return activeStream.isCancelled()
        || activeStream.isFinished()
        || aiStreamRegistry.get(activeStream.getSessionId()) != activeStream;
  }

  void finishSuperseded(AiStreamRegistry.ActiveStream activeStream) {
    try {
      if (activeStream.tryMarkFinished()) {
        AiChatBudgetFallbackSupport.cancelActiveTurnBudget(activeStream);
        metrics.recordCancelled(
            activeStream, streamModel(activeStream), streamFallback(activeStream));
        String partial = activeStream.getPartialAnswer().toString();
        Usage usage = AiChatTokenSettlementSupport.accumulatedUsage(activeStream);
        persistAssistantMessage(activeStream, partial, "{\"interrupted\":true}", usage, true);
        recordTokenUsage(activeStream, streamModel(activeStream), usage, false);
        disposeSubscription(activeStream);
        try {
          sendBufferedEvent(
              activeStream, "stopped", eventWriter.toStoppedJson("SUPERSEDED_BY_NEW_REQUEST"));
        } finally {
          completeEmitter(activeStream);
        }
      }
    } finally {
      aiStreamRegistry.remove(activeStream.getSessionId(), activeStream);
    }
  }

  /** 安全释放模型流订阅（终止处置协作类亦复用）。 */
  void disposeSubscription(AiStreamRegistry.ActiveStream activeStream) {
    reactor.core.Disposable subscription = activeStream.getSubscription();
    if (subscription != null && !subscription.isDisposed()) {
      subscription.dispose();
    }
  }

  @SuppressWarnings("PMD.AvoidCatchingGenericException") // 存储异常降级：落库异常不阻断后续流终态处理
  private void persistAssistantMessage(
      AiStreamRegistry.ActiveStream activeStream,
      String content,
      String payload,
      Usage usage,
      boolean deleteIfEmpty) {
    Long messageId = activeStream.getAssistantMessageId();
    try {
      boolean updated =
          assistantMessageStore.complete(
              messageId,
              content,
              payload,
              usage == null || usage.getTotalTokens() == null ? 0 : usage.getTotalTokens());
      if (!updated) {
        log.error(
            "AI assistant message save failed, sessionId={}, messageId={}",
            activeStream.getSessionId(),
            messageId);
      } else if (deleteIfEmpty && (content == null || content.isBlank())) {
        assistantMessageStore.deleteIfEmpty(messageId);
      }
    } catch (RuntimeException exception) {
      log.error(
          "AI assistant message save exception, sessionId={}, messageId={}",
          activeStream.getSessionId(),
          messageId,
          exception);
    }
  }

  /** 中断口径落库（错误处置链使用）：payload 标记 interrupted，空内容时删除占位消息。 */
  void persistInterrupted(AiStreamRegistry.ActiveStream activeStream, String content) {
    persistAssistantMessage(
        activeStream,
        content,
        "{\"interrupted\":true}",
        AiChatTokenSettlementSupport.accumulatedUsage(activeStream),
        true);
  }

  /** 静态兜底口径落库（错误处置链使用）：payload 标记 fallback，不因空内容删除。 */
  void persistFallbackMessage(AiStreamRegistry.ActiveStream activeStream, String content) {
    persistAssistantMessage(
        activeStream,
        content,
        "{\"fallback\":true}",
        AiChatTokenSettlementSupport.accumulatedUsage(activeStream),
        false);
  }

  /** 预算触顶但已有部分输出或证据时的审计落库与引用提取。 */
  void persistBudgetExhaustedEvidence(
      AiStreamRegistry.ActiveStream activeStream,
      String effectiveModel,
      String content,
      Usage usage,
      List<AiReferenceCollector.Reference> references,
      List<SourceReference> sources,
      List<Integer> citations) {
    AiChatStreamContext context = activeStream.getContext();
    long costMs = context == null ? 0L : System.currentTimeMillis() - context.roundStart();
    persistAssistantMessage(
        activeStream,
        content,
        eventWriter.toAuditJson(
            effectiveModel,
            promptService.getPromptVersion(),
            promptService.getPromptSource().name(),
            costMs,
            usage,
            references,
            sources,
            citations),
        usage,
        false);
  }

  /** 上报流式对话 usage；工具环与普通对话共用同一口径。 */
  void recordTokenUsage(AiStreamRegistry.ActiveStream activeStream, String model, Usage usage) {
    recordTokenUsage(activeStream, model, usage, true);
  }

  void recordTokenUsage(
      AiStreamRegistry.ActiveStream activeStream, String model, Usage usage, boolean success) {
    AiChatTokenSettlementSupport.settleOrRecordUsage(
        activeStream,
        model,
        usage,
        success,
        tokenUsageRecorderSupplier.get(),
        tokenBudgetServiceSupplier.get());
  }

  List<Integer> extractCitations(String content, List<SourceReference> sources) {
    return CitationSupport.extractCitations(content, sources);
  }

  /** 解析当前生效的对齐阈值：供给器返回 null（旁路/未装配）时回落默认常量。 */
  private CitationThresholds resolveCitationThresholds() {
    CitationThresholds resolved = citationThresholdsSupplier.get();
    return resolved == null ? CitationThresholds.defaults() : resolved;
  }

  private SelfRagResult applySelfRag(
      String content, List<SourceReference> sources, List<Integer> citations) {
    SelfRagReflector reflector =
        sources != null && !sources.isEmpty() && reflectorSupplier != null
            ? reflectorSupplier.get()
            : null;
    SelfRagResult result =
        reflector == null ? null : reflector.reflect(content, sources, citations);
    return result == null ? new SelfRagResult(content, citations) : result;
  }

  @SuppressWarnings("PMD.OnlyOneReturn") // 3 处守卫早返回均需跳过后续落库与指标完成，并由 finally 统一清理订阅与注册表
  void finishStreamNormally(
      AiStreamRegistry.ActiveStream activeStream,
      AiChatStreamContext context,
      String effectiveModel,
      Usage[] usageHolder,
      java.util.concurrent.atomic.AtomicBoolean thinkingFinished) {
    Long sessionId = context.sessionId();
    if (shouldAbort(activeStream)) {
      finishSuperseded(activeStream);
      return;
    }
    boolean completed = false;
    try {
      if (activeStream.tryMarkFinished()) {
        if (context.thinking()
            && thinkingFinished.compareAndSet(false, true)
            && !sendBufferedEvent(activeStream, "thinking", eventWriter.toThinkingJson("", true))) {
          sendFailureGuard.handleClaimedTerminalSendFailure(
              activeStream, effectiveModel, context.fallback(), usageHolder);
          return;
        }
        List<AiReferenceCollector.Reference> references =
            context.referenceCollector().getReferences();
        Usage usage = AiChatTokenSettlementSupport.resolveTerminalUsage(activeStream, usageHolder);
        String content = activeStream.getPartialAnswer().toString();
        List<SourceReference> sources = activeStream.getSources();
        // fix-citation-alignment 任务 2.1：落库/citations 前对齐编号（不回放已流出 SSE token）
        // fix-citation-threshold-config 任务 1.2：阈值从动态配置实时解析（缺失/越界回落默认常量）
        content = CitationAligner.align(content, sources, resolveCitationThresholds()).text();
        List<Integer> citations = extractCitations(content, sources);
        // add-self-rag-reflection 任务 1.1：生成侧反思校验与过滤（触发前提 hasSources）
        SelfRagResult reflected = applySelfRag(content, sources, citations);
        content = reflected.answer();
        citations = reflected.citations();
        if (!references.isEmpty()
            && !sendBufferedEvent(
                activeStream, "references", eventWriter.toReferencesJson(references, citations))) {
          sendFailureGuard.handleClaimedTerminalSendFailure(
              activeStream, effectiveModel, context.fallback(), usageHolder);
          return;
        }
        persistAssistantMessage(
            activeStream,
            content,
            eventWriter.toAuditJson(
                effectiveModel,
                promptService.getPromptVersion(),
                promptService.getPromptSource().name(),
                System.currentTimeMillis() - context.roundStart(),
                usage,
                references,
                sources,
                citations),
            usage,
            false);
        recordTokenUsage(activeStream, effectiveModel, usage);
        AiMemoryOrchestrator memoryOrchestrator = memoryOrchestratorSupplier.get();
        if (memoryOrchestrator != null && !content.isBlank()) {
          memoryOrchestrator.onRoundCompleted(
              sessionId,
              context.currentUser() == null ? null : context.currentUser().getId(),
              AiChatBudgetFallbackSupport.lastUserMessage(context.messages()),
              content);
        }
        if (sendBufferedEvent(
            activeStream, "done", eventWriter.toDoneJson(String.valueOf(sessionId), usage))) {
          metrics.recordCompleted(activeStream, effectiveModel, context.fallback());
          completeEmitter(activeStream);
          completed = true;
        }
      } else {
        completed = true;
      }
    } finally {
      if (!completed) {
        disposeSubscription(activeStream);
      }
      aiStreamRegistry.remove(sessionId, activeStream);
    }
  }

  /** 当前流的实际生效模型（上下文覆盖优先，缺省回落生命周期配置）。 */
  String streamModel(AiStreamRegistry.ActiveStream activeStream) {
    AiChatStreamContext context = activeStream.getContext();
    return context == null ? modelName : context.effectiveModel(modelName);
  }

  boolean streamFallback(AiStreamRegistry.ActiveStream activeStream) {
    AiChatStreamContext context = activeStream.getContext();
    return context != null && context.fallback();
  }
}
