package com.slz.crm.server.ai;

import com.slz.crm.platform.contract.DynamicConfigService;
import com.slz.crm.platform.contract.ModelCallOptions;
import com.slz.crm.platform.contract.ModelProvider;
import com.slz.crm.platform.token.TokenBudgetService;
import com.slz.crm.server.properties.AiProperties;
import com.slz.crm.server.service.AiMessageService;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** AI 助手 SSE 生命周期：负责模型流订阅、事件缓冲、协作式中止与助手消息终态落库，具体块处理、收尾与恢复委托给同包协作类。 */
@Slf4j
@Component
public class AiChatStreamLifecycle {

  private final ChatClient.Builder chatClientBuilder;
  private final AiProperties aiProperties;
  private final AiChatStreamHeartbeat heartbeat;
  private final String modelName;
  private final AiChatStreamChunkProcessor chunkProcessor;
  private final AiChatStreamFinalizer finalizer;
  private final AiChatStreamErrorRecovery errorRecovery;
  private final AiToolCallCoordinator toolCallCoordinator = new AiToolCallCoordinator();

  /** ModelProvider 实现归 base；缺失时保留 CRM 原有 ChatClient 兼容路径。 */
  @Autowired(required = false)
  private ObjectProvider<ModelProvider> modelProviderProvider;

  /** 记忆加工是可选增强；测试或旁路组件缺失时不得影响主答。 */
  @Autowired(required = false)
  private AiMemoryOrchestrator memoryOrchestrator;

  /** Spring AI 兼容路径（含工具循环）也必须上报 usage，避免模型计量盲区。 */
  @Autowired(required = false)
  private ObjectProvider<com.slz.crm.platform.contract.TokenUsageRecorder>
      tokenUsageRecorderProvider;

  /** Self-RAG 生成侧反思服务。 */
  @Autowired(required = false)
  private ObjectProvider<SelfRagReflector> selfRagReflectorProvider;

  /** 动态配置读取入口（用于解析 {@code rag.retrieval.citation.*} 引用对齐阈值）。 */
  @Autowired(required = false)
  private ObjectProvider<DynamicConfigService> dynamicConfigProvider;

  /** Token 预算与原子结算服务（可选）。 */
  @Autowired(required = false)
  private ObjectProvider<TokenBudgetService> tokenBudgetServiceProvider;

  /** {@code aiMessageService} 保留在构造器参数中以维持注入与测试签名兼容。 */
  @SuppressWarnings("PMD.UnusedFormalParameter") // 构造器按位注入的签名契约，删参等于改动 Spring 装配面
  public AiChatStreamLifecycle(
      ChatClient.Builder chatClientBuilder,
      AiProperties aiProperties,
      AiMessageService aiMessageService,
      AiStreamRegistry aiStreamRegistry,
      AiChatPromptService promptService,
      AiChatSseEventWriter eventWriter,
      AiChatStreamHeartbeat heartbeat,
      AiChatMetrics metrics,
      AiAssistantMessageStore assistantMessageStore,
      @Value("${spring.ai.chat.options.model:qwen-plus}") String modelName) {
    this.chatClientBuilder = chatClientBuilder;
    this.aiProperties = aiProperties;
    this.heartbeat = heartbeat;
    this.modelName = modelName;
    this.finalizer =
        new AiChatStreamFinalizer(
            eventWriter,
            assistantMessageStore,
            aiStreamRegistry,
            metrics,
            promptService,
            () -> memoryOrchestrator,
            () ->
                tokenUsageRecorderProvider == null
                    ? null
                    : tokenUsageRecorderProvider.getIfAvailable(),
            () ->
                tokenBudgetServiceProvider == null
                    ? null
                    : tokenBudgetServiceProvider.getIfAvailable(),
            () ->
                selfRagReflectorProvider == null ? null : selfRagReflectorProvider.getIfAvailable(),
            () ->
                CitationThresholdsResolver.resolve(
                    dynamicConfigProvider == null ? null : dynamicConfigProvider.getIfAvailable()),
            modelName);
    this.chunkProcessor = new AiChatStreamChunkProcessor(finalizer, metrics, modelName);
    this.errorRecovery =
        new AiChatStreamErrorRecovery(
            finalizer, aiProperties, aiStreamRegistry, metrics, this::subscribe);
  }

  /**
   * 订阅模型流（有界多轮模型+工具循环入口）。
   *
   * @param activeStream 当前活跃流
   * @param context 请求上下文
   */
  public void subscribe(AiStreamRegistry.ActiveStream activeStream, AiChatStreamContext context) {
    if (activeStream.isFinished()) {
      return;
    }
    heartbeat.start(activeStream, () -> finalizer.sendHeartbeat(activeStream));
    subscribeStep(activeStream, context, true);
  }

  private void subscribeStep(
      AiStreamRegistry.ActiveStream activeStream, AiChatStreamContext context, boolean allowTools) {
    if (!activeStream.isFinished()) {
      activeStream.setContext(context);
      TurnExecutionBudget budget = context.budget();
      String effectiveModel = context.effectiveModel(modelName);
      if (budget == null || budget.tryAcquireModelCall()) {
        launchModelStep(activeStream, context, effectiveModel, budget, allowTools);
      } else if (!budget.isCancelled()) {
        errorRecovery.handleBudgetExhausted(activeStream, effectiveModel);
      }
    }
  }

  private void launchModelStep(
      AiStreamRegistry.ActiveStream activeStream,
      AiChatStreamContext context,
      String effectiveModel,
      TurnExecutionBudget budget,
      boolean allowTools) {
    Long sessionId = context.sessionId();
    ModelCallOptions callOptions =
        buildModelCallOptions(activeStream, context, sessionId, effectiveModel, allowTools);
    AiThinkTagStripper.StreamingStripper thinkStripper = AiThinkTagStripper.streaming();
    AtomicBoolean thinkingFinished = new AtomicBoolean(false);
    org.springframework.ai.chat.metadata.Usage[] usageHolder =
        new org.springframework.ai.chat.metadata.Usage[1];
    TurnExecutionUsageLedger.StepUsageTracker stepUsage =
        budget == null ? null : budget.startModelStepUsage();
    List<AssistantMessage.ToolCall> stepToolCalls = new ArrayList<>();
    StringBuilder stepText = new StringBuilder();

    Flux<ChatResponse> responseFlux =
        openResponseFlux(activeStream, context, sessionId, effectiveModel, callOptions, allowTools);
    Duration[] stepTimeouts = resolveStepTimeouts(budget);
    reactor.core.Disposable subscription =
        responseFlux
            .timeout(Mono.delay(stepTimeouts[0]), ignored -> Mono.delay(stepTimeouts[1]))
            .timeout(Mono.delay(stepTimeouts[2]))
            .doOnNext(
                response ->
                    chunkProcessor.handleChatChunk(
                        activeStream,
                        response,
                        usageHolder,
                        context.thinking(),
                        thinkStripper,
                        thinkingFinished,
                        stepToolCalls,
                        stepText))
            .doOnComplete(
                () ->
                    completeModelStep(
                        activeStream,
                        context,
                        effectiveModel,
                        stepUsage,
                        usageHolder,
                        thinkingFinished,
                        stepToolCalls,
                        stepText.toString(),
                        allowTools))
            // 错误必须在流内通过 onErrorResume 吸收并以 Flux.empty() 收束，避免逃逸到 Hooks.onErrorDropped；
            // doOnComplete 需置于 onErrorResume 上游，防止错误路径误触发正常完成收尾。
            .onErrorResume(
                error -> {
                  errorRecovery.handleStreamError(activeStream, effectiveModel, error);
                  return Flux.empty();
                })
            .subscribe();
    activeStream.setSubscription(subscription);
  }

  private void completeModelStep(
      AiStreamRegistry.ActiveStream activeStream,
      AiChatStreamContext context,
      String effectiveModel,
      TurnExecutionUsageLedger.StepUsageTracker stepUsage,
      org.springframework.ai.chat.metadata.Usage[] usageHolder,
      AtomicBoolean thinkingFinished,
      List<AssistantMessage.ToolCall> stepToolCalls,
      String stepText,
      boolean allowTools) {
    TurnExecutionBudget budget = context.budget();
    if (budget != null) {
      budget.commitStepUsage(stepUsage, usageHolder[0]);
    }
    if (!stepToolCalls.isEmpty() && allowTools) {
      handleToolRound(
          activeStream, context, effectiveModel, stepToolCalls, stepText, thinkingFinished);
    } else {
      org.springframework.ai.chat.metadata.Usage accumulated =
          budget == null ? null : budget.accumulatedUsageSnapshot();
      org.springframework.ai.chat.metadata.Usage[] finalUsage =
          accumulated != null
              ? new org.springframework.ai.chat.metadata.Usage[] {accumulated}
              : usageHolder;
      finalizer.finishStreamNormally(
          activeStream, context, effectiveModel, finalUsage, thinkingFinished);
    }
  }

  private void handleToolRound(
      AiStreamRegistry.ActiveStream activeStream,
      AiChatStreamContext context,
      String effectiveModel,
      List<AssistantMessage.ToolCall> stepToolCalls,
      String stepText,
      AtomicBoolean thinkingFinished) {
    if (finalizer.shouldAbort(activeStream)) {
      finalizer.finishSuperseded(activeStream);
    } else {
      TurnExecutionBudget budget = context.budget();
      context
          .messages()
          .add(
              new AssistantMessage(
                  stepText == null ? "" : stepText, Map.of(), List.copyOf(stepToolCalls)));
      Map<String, Object> toolContextMap =
          AiChatBudgetFallbackSupport.buildToolContext(activeStream, context, context.sessionId());
      AiToolCallCoordinator.BatchExecutionResult batch =
          toolCallCoordinator.executeBatch(
              stepToolCalls,
              context.toolCallbacks(),
              toolContextMap,
              budget,
              context.currentUser());
      context.messages().add(new ToolResponseMessage(batch.responses()));
      if (finalizer.shouldAbort(activeStream)) {
        finalizer.finishSuperseded(activeStream);
      } else if (batch.deadlineExpired() || (budget != null && budget.isDeadlineExpired())) {
        errorRecovery.handleBudgetExhausted(activeStream, effectiveModel);
      } else if (batch.stopToolDispatch()) {
        context.messages().add(new SystemMessage("本轮工具调用已停止，请不要再请求任何工具，直接基于已获得的检索材料和工具结果回答用户问题。"));
        subscribeStep(activeStream, context, false);
      } else {
        subscribeStep(activeStream, context, true);
      }
      if (thinkingFinished.get() && log.isTraceEnabled()) {
        log.trace("tool round completed with thinking finished");
      }
    }
  }

  private Duration[] resolveStepTimeouts(TurnExecutionBudget budget) {
    return AiChatBudgetFallbackSupport.resolveStepTimeouts(
        budget, aiProperties, resolveLlmTimeout());
  }

  long resolveTotalTimeoutSeconds() {
    return AiChatBudgetFallbackSupport.resolveTotalTimeoutSeconds(aiProperties);
  }

  /**
   * 发送带续传缓冲的业务事件；发送失败时由统一守卫核验归属、认领终态或保留失败帧，供直写出入口使用。
   *
   * @return 发送成功，或失败来自已被替换的连接（失败帧留待续传交付）
   */
  public boolean sendBufferedEvent(
      AiStreamRegistry.ActiveStream activeStream, String event, String data) {
    return finalizer.sendBufferedEvent(activeStream, event, data);
  }

  /** 起始事件写失败已由守卫认领终态时的收尾入口：保留终态重放索引并删除空占位消息。 */
  public void finishInitialWriteFailure(AiStreamRegistry.ActiveStream activeStream) {
    finalizer.finishInitialWriteFailure(activeStream);
  }

  /**
   * 解析 LLM 流式超时秒数：缺省 / 无效（{@code null} 或 {@code <=0}）一律回落默认 60s。注意 {@code <=0} 不是「不限」——反应式 {@code
   * .timeout} 是流式路唯一超时保护，配 0 会让每条流刚订阅即超时。
   */
  Duration resolveLlmTimeout() {
    Integer timeoutSeconds = aiProperties.getLlmTimeoutSeconds();
    Duration result;
    if (timeoutSeconds == null || timeoutSeconds <= 0) {
      log.warn(
          "crm.ai.llm-timeout-seconds 配置无效（实际值={}）：<=0 不是「不限」而是会让反应式超时立刻触发；" + "已回落默认 {} 秒",
          timeoutSeconds,
          60);
      result = Duration.ofSeconds(60);
    } else {
      result = Duration.ofSeconds(timeoutSeconds);
    }
    return result;
  }

  /** 解析流式首响应块（TTFT）超时：缺省 / 无效（{@code null} 或 {@code <=0}）回落 {@link #resolveLlmTimeout()}。 */
  Duration resolveFirstTokenTimeout() {
    Integer seconds = aiProperties.getFirstTokenTimeoutSeconds();
    return seconds != null && seconds > 0 ? Duration.ofSeconds(seconds) : resolveLlmTimeout();
  }

  /** 解析流式 chunk 间空闲读超时：缺省 / 无效（{@code null} 或 {@code <=0}）回落 {@link #resolveLlmTimeout()}。 */
  Duration resolveIdleTimeout() {
    Integer seconds = aiProperties.getIdleTimeoutSeconds();
    return seconds != null && seconds > 0 ? Duration.ofSeconds(seconds) : resolveLlmTimeout();
  }

  /** 打开模型响应流：工具环由本类显式有界循环承载，Provider 缺失时回退 ChatClient 兼容路径。 */
  private Flux<ChatResponse> openResponseFlux(
      AiStreamRegistry.ActiveStream activeStream,
      AiChatStreamContext context,
      Long sessionId,
      String effectiveModel,
      ModelCallOptions callOptions,
      boolean allowTools) {
    ModelProvider modelProvider =
        modelProviderProvider == null ? null : modelProviderProvider.getIfAvailable();
    Flux<ChatResponse> responseFlux;
    if (modelProvider != null) {
      responseFlux = modelProvider.streamChat(new Prompt(context.messages()), callOptions);
    } else {
      ChatClient.ChatClientRequestSpec requestSpec =
          chatClientBuilder.build().prompt().messages(context.messages());
      boolean hasTools = !context.toolCallbacks().isEmpty();
      if (context.thinking() || context.modelOverride() != null || hasTools) {
        // 兼容路径使用 Spring AI 通用 options；有工具时必须关闭内部工具环，交由外层预算与协调器派发。
        requestSpec =
            requestSpec.options(
                AiChatBudgetFallbackSupport.buildFallbackOptions(
                    activeStream, context, sessionId, effectiveModel, allowTools));
      }
      if (allowTools && hasTools) {
        requestSpec =
            requestSpec
                .toolCallbacks(context.toolCallbacks())
                .toolContext(
                    AiChatBudgetFallbackSupport.buildToolContext(activeStream, context, sessionId));
      }
      responseFlux = requestSpec.stream().chatResponse();
    }
    return responseFlux;
  }

  /** 处理模型流错误，必要时降级备用模型（委托 {@link AiChatStreamErrorRecovery}，公共 API 不变）。 */
  public void handleStreamError(
      AiStreamRegistry.ActiveStream activeStream, String effectiveModel, Throwable error) {
    errorRecovery.handleStreamError(activeStream, effectiveModel, error);
  }

  /**
   * 用户取消或接管旧流（委托 {@link AiChatStreamErrorRecovery}，公共 API 不变）。
   *
   * @return 是否执行了取消
   */
  public boolean cancel(AiStreamRegistry.ActiveStream activeStream, Long sessionId) {
    return errorRecovery.cancel(activeStream, sessionId);
  }

  /** 客户端断开或超时兜底清理（委托 {@link AiChatStreamErrorRecovery}，公共 API 不变）。 */
  public void cleanup(AiStreamRegistry.ActiveStream activeStream, String reason) {
    errorRecovery.cleanup(activeStream, reason);
  }

  /** 已在同一连接/续传同步边界内认领终态后的断开清理（避免再次抢占终态）。 */
  public void cleanupClaimed(AiStreamRegistry.ActiveStream activeStream, String reason) {
    errorRecovery.cleanupClaimed(activeStream, reason);
  }

  /** 发送 SSE 心跳（包内入口，委托 {@link AiChatStreamFinalizer}）。 */
  void sendHeartbeat(AiStreamRegistry.ActiveStream activeStream) {
    finalizer.sendHeartbeat(activeStream);
  }

  /** 装配中立模型调用参数；有工具时透传 internalToolExecutionEnabled=false 交由上层有界循环控制。 */
  private ModelCallOptions buildModelCallOptions(
      AiStreamRegistry.ActiveStream activeStream,
      AiChatStreamContext context,
      Long sessionId,
      String effectiveModel,
      boolean allowTools) {
    List<org.springframework.ai.tool.ToolCallback> callbacks =
        allowTools ? List.copyOf(context.toolCallbacks()) : List.of();
    Map<String, Object> extra =
        callbacks.isEmpty() ? Map.of() : Map.of("internalToolExecutionEnabled", Boolean.FALSE);
    return new ModelCallOptions(
        effectiveModel,
        context.thinking(),
        null,
        null,
        callbacks,
        AiChatBudgetFallbackSupport.buildToolContext(activeStream, context, sessionId),
        extra);
  }
}
