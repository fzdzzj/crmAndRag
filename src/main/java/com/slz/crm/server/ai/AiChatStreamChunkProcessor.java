package com.slz.crm.server.ai;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** SSE 模型块处理协作类：处理思考增量提取与推送、可见文本过滤与 delta 推送，终态处置委托给 {@link AiChatStreamFinalizer}。 */
class AiChatStreamChunkProcessor {

  private final AiChatStreamFinalizer finalizer;
  private final AiChatMetrics metrics;
  private final String modelName;

  AiChatStreamChunkProcessor(
      AiChatStreamFinalizer finalizer, AiChatMetrics metrics, String modelName) {
    this.finalizer = finalizer;
    this.metrics = metrics;
    this.modelName = modelName;
  }

  /** 处理一次模型响应块（兼容无工具收集调用方）。 */
  void handleChatChunk(
      AiStreamRegistry.ActiveStream activeStream,
      org.springframework.ai.chat.model.ChatResponse chatResponse,
      org.springframework.ai.chat.metadata.Usage[] usageHolder,
      boolean thinking,
      AiThinkTagStripper.StreamingStripper thinkStripper,
      AtomicBoolean thinkingFinished) {
    handleChatChunk(
        activeStream,
        chatResponse,
        usageHolder,
        thinking,
        thinkStripper,
        thinkingFinished,
        null,
        null);
  }

  /** 处理一次模型响应块，同步收集工具调用请求与步级文本。 */
  void handleChatChunk(
      AiStreamRegistry.ActiveStream activeStream,
      org.springframework.ai.chat.model.ChatResponse chatResponse,
      org.springframework.ai.chat.metadata.Usage[] usageHolder,
      boolean thinking,
      AiThinkTagStripper.StreamingStripper thinkStripper,
      AtomicBoolean thinkingFinished,
      List<org.springframework.ai.chat.messages.AssistantMessage.ToolCall> toolCallsCollector,
      StringBuilder stepTextCollector) {
    if (finalizer.shouldAbort(activeStream)) {
      finalizer.finishSuperseded(activeStream);
    } else if (chatResponse != null) {
      if (chatResponse.getMetadata() != null
          && hasAnyUsage(chatResponse.getMetadata().getUsage())) {
        org.springframework.ai.chat.metadata.Usage stepUsage =
            chatResponse.getMetadata().getUsage();
        usageHolder[0] = stepUsage;
        AiChatStreamContext context = activeStream.getContext();
        if (context != null && context.budget() != null) {
          context.budget().updateActiveStepUsage(stepUsage);
        }
      }
      if (chatResponse.getResult() != null && chatResponse.getResult().getOutput() != null) {
        org.springframework.ai.chat.messages.AssistantMessage output =
            chatResponse.getResult().getOutput();
        collectToolCalls(output, toolCallsCollector);
        if (stepTextCollector != null && output.getText() != null) {
          stepTextCollector.append(output.getText());
        }
        processChunkOutput(activeStream, output, thinking, thinkStripper, thinkingFinished);
      }
    }
  }

  private void collectToolCalls(
      org.springframework.ai.chat.messages.AssistantMessage output,
      List<org.springframework.ai.chat.messages.AssistantMessage.ToolCall> collector) {
    if (collector != null && output.hasToolCalls() && output.getToolCalls() != null) {
      for (org.springframework.ai.chat.messages.AssistantMessage.ToolCall call :
          output.getToolCalls()) {
        if (call != null) {
          collector.add(call);
        }
      }
    }
  }

  private boolean hasAnyUsage(org.springframework.ai.chat.metadata.Usage usage) {
    boolean result = false;
    if (usage != null) {
      int prompt = usage.getPromptTokens() == null ? 0 : usage.getPromptTokens();
      int completion = usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens();
      int total = usage.getTotalTokens() == null ? 0 : usage.getTotalTokens();
      result = prompt > 0 || completion > 0 || total > 0;
    }
    return result;
  }

  /** 处理一次模型输出：思考增量 → 可见文本过滤（含思考结束事件与首 token 统计）→ delta 推送； 任一缓冲事件发送失败返回 true 表示本次输出处理中断。 */
  private boolean processChunkOutput(
      AiStreamRegistry.ActiveStream activeStream,
      org.springframework.ai.chat.messages.AssistantMessage output,
      boolean thinking,
      AiThinkTagStripper.StreamingStripper thinkStripper,
      AtomicBoolean thinkingFinished) {
    boolean interrupted = false;
    if (thinking) {
      interrupted = processThinkingChunk(activeStream, output);
    }
    if (!interrupted) {
      interrupted =
          processVisibleChunk(activeStream, output, thinking, thinkStripper, thinkingFinished);
    }
    return interrupted;
  }

  /** 思考增量处理：提取并发送思考缓冲事件，发送失败返回 true 表示中断。 */
  private boolean processThinkingChunk(
      AiStreamRegistry.ActiveStream activeStream,
      org.springframework.ai.chat.messages.AssistantMessage output) {
    boolean interrupted = false;
    String reasoningContent = extractThinking(output.getMetadata());
    if (reasoningContent != null
        && !reasoningContent.isBlank()
        && !finalizer.sendBufferedEvent(
            activeStream, "thinking", eventWriter().toThinkingJson(reasoningContent, false))) {
      interrupted = true;
    }
    return interrupted;
  }

  /** 可见文本处理：发送思考结束事件、首 token 统计、追加 partialAnswer 并推送 delta。 */
  private boolean processVisibleChunk(
      AiStreamRegistry.ActiveStream activeStream,
      org.springframework.ai.chat.messages.AssistantMessage output,
      boolean thinking,
      AiThinkTagStripper.StreamingStripper thinkStripper,
      AtomicBoolean thinkingFinished) {
    boolean interrupted = false;
    String rawText = output.getText();
    String visibleText =
        rawText == null
            ? ""
            : thinkStripper.filter(
                rawText,
                thinking
                    ? piece ->
                        finalizer.sendBufferedEvent(
                            activeStream, "thinking", eventWriter().toThinkingJson(piece, false))
                    : null);
    if (!visibleText.isEmpty()
        && thinking
        && thinkingFinished.compareAndSet(false, true)
        && !finalizer.sendBufferedEvent(
            activeStream, "thinking", eventWriter().toThinkingJson("", true))) {
      interrupted = true;
    }
    if (!interrupted && !visibleText.isEmpty()) {
      if (activeStream.markFirstToken()) {
        AiChatStreamContext streamContext = activeStream.getContext();
        metrics.recordFirstToken(
            activeStream, streamContext.effectiveModel(modelName), streamContext.fallback());
      }
      activeStream.getPartialAnswer().append(visibleText);
      if (!finalizer.sendBufferedEvent(
          activeStream, "delta", eventWriter().toDeltaJson(visibleText))) {
        interrupted = true;
      }
    }
    return interrupted;
  }

  /** DashScope 会把 reasoning_content 放入 AssistantMessage metadata；键名做兼容读取。 */
  private String extractThinking(Map<String, Object> metadata) {
    String result = "";
    if (metadata != null && !metadata.isEmpty()) {
      for (String key : List.of("reasoningContent", "reasoning_content", "thinking")) {
        Object value = metadata.get(key);
        if (value instanceof String text && !text.isBlank()) {
          result = text;
          break;
        }
      }
    }
    return result;
  }

  private AiChatSseEventWriter eventWriter() {
    return finalizer.eventWriter();
  }
}
