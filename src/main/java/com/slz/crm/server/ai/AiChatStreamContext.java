package com.slz.crm.server.ai;

import com.slz.crm.pojo.ao.RoleAO;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

public record AiChatStreamContext(
    Long sessionId,
    SseEmitter emitter,
    List<Message> messages,
    List<ToolCallback> toolCallbacks,
    String modelOverride,
    boolean fallback,
    boolean thinking,
    int connectionRetry,
    long roundStart,
    AtomicInteger repairCounter,
    AiReferenceCollector referenceCollector,
    RoleAO currentUser,
    TurnExecutionBudget budget) {

  /** 兼容旧 12 参构造签名，缺省自动绑定默认单轮预算。 */
  public AiChatStreamContext(
      Long sessionId,
      SseEmitter emitter,
      List<Message> messages,
      List<ToolCallback> toolCallbacks,
      String modelOverride,
      boolean fallback,
      boolean thinking,
      int connectionRetry,
      long roundStart,
      AtomicInteger repairCounter,
      AiReferenceCollector referenceCollector,
      RoleAO currentUser) {
    this(
        sessionId,
        emitter,
        messages,
        toolCallbacks,
        modelOverride,
        fallback,
        thinking,
        connectionRetry,
        roundStart,
        repairCounter,
        referenceCollector,
        currentUser,
        TurnExecutionBudget.create("", 180L, 14, 10, 1));
  }

  public static AiChatStreamContext initial(
      Long sessionId,
      SseEmitter emitter,
      List<Message> messages,
      List<ToolCallback> toolCallbacks,
      long roundStart,
      RoleAO currentUser) {
    return initial(sessionId, emitter, messages, toolCallbacks, roundStart, currentUser, false);
  }

  /** 创建带思考开关的初始上下文；fallback 会保留原始开关。 */
  public static AiChatStreamContext initial(
      Long sessionId,
      SseEmitter emitter,
      List<Message> messages,
      List<ToolCallback> toolCallbacks,
      long roundStart,
      RoleAO currentUser,
      boolean thinking) {
    return initial(
        sessionId,
        emitter,
        messages,
        toolCallbacks,
        roundStart,
        currentUser,
        thinking,
        TurnExecutionBudget.create("", 180L, 14, 10, 1));
  }

  /** 创建带显式单轮共享预算的初始上下文。 */
  public static AiChatStreamContext initial(
      Long sessionId,
      SseEmitter emitter,
      List<Message> messages,
      List<ToolCallback> toolCallbacks,
      long roundStart,
      RoleAO currentUser,
      boolean thinking,
      TurnExecutionBudget budget) {
    List<Message> mutableMessages =
        messages == null ? new ArrayList<>() : new ArrayList<>(messages);
    List<ToolCallback> safeTools = toolCallbacks == null ? List.of() : List.copyOf(toolCallbacks);
    TurnExecutionBudget effectiveBudget =
        budget != null ? budget : TurnExecutionBudget.create("", 180L, 14, 10, 1);
    return new AiChatStreamContext(
        sessionId,
        emitter,
        mutableMessages,
        safeTools,
        null,
        false,
        thinking,
        0,
        roundStart,
        new AtomicInteger(0),
        new AiReferenceCollector(),
        currentUser,
        effectiveBudget);
  }

  /** 零输出连接型错误重试；保持同一模型、思考开关与单轮预算，仅递增重试次数。 */
  public AiChatStreamContext forConnectionRetry() {
    return new AiChatStreamContext(
        sessionId,
        emitter,
        messages,
        toolCallbacks,
        modelOverride,
        fallback,
        thinking,
        connectionRetry + 1,
        roundStart,
        repairCounter,
        referenceCollector,
        currentUser,
        budget);
  }

  public AiChatStreamContext forFallback(String fallbackModel) {
    return new AiChatStreamContext(
        sessionId,
        emitter,
        messages,
        toolCallbacks,
        fallbackModel,
        true,
        thinking,
        0,
        roundStart,
        repairCounter,
        referenceCollector,
        currentUser,
        budget);
  }

  public String effectiveModel(String defaultModel) {
    return modelOverride != null ? modelOverride : defaultModel;
  }
}
