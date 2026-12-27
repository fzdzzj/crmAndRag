package com.slz.crm.server.service.impl;

import com.slz.crm.platform.contract.AssistantChatRequest;
import com.slz.crm.platform.contract.TokenUsageType;
import com.slz.crm.platform.security.ContentRiskBlockedException;
import com.slz.crm.platform.token.TokenBudgetDecision;
import com.slz.crm.platform.token.TokenBudgetRequest;
import com.slz.crm.platform.token.TokenBudgetScope;
import com.slz.crm.platform.token.TokenBudgetService;
import com.slz.crm.pojo.ao.RoleAO;
import com.slz.crm.pojo.entity.AiSessionEntity;
import com.slz.crm.server.ai.AiChatImageUnderstandingService;
import com.slz.crm.server.ai.AiChatResume;
import com.slz.crm.server.ai.AiChatSseEventWriter;
import com.slz.crm.server.ai.AiRateLimiter;
import com.slz.crm.server.ai.AiStreamRegistry;
import com.slz.crm.server.ai.TurnExecutionBudget;
import com.slz.crm.server.properties.AiProperties;
import com.slz.crm.server.service.AiSessionService;
import java.util.List;
import java.util.function.BiConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.core.env.Environment;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** AI 会话恢复与解析辅助支持类：处理流式续传、sessionId 解析、末条用户消息定位与图片资料块拼装，依赖经参数传入。 */
final class AiChatResumeSupport {

  private static final Logger LOG = LoggerFactory.getLogger(AiChatResumeSupport.class);

  private AiChatResumeSupport() {}

  /**
   * 恢复中断流检查：携带有效 generationId 且接管成功时完成流式续传并返回 true。
   *
   * @param currentUser 当前用户
   * @param emitter SSE 发射器
   * @param resume 恢复上下文
   * @param requestedSessionId 解析出的会话 ID
   * @return true 表示恢复分支已完成流式输出，调用方应直接终止
   */
  static boolean resumeRequestedAndCompleted(
      RoleAO currentUser,
      SseEmitter emitter,
      AiChatResume resume,
      Long requestedSessionId,
      AiSessionService aiSessionService,
      AiStreamRegistry aiStreamRegistry,
      AiChatSseEventWriter eventWriter,
      BiConsumer<AiStreamRegistry.ActiveStream, SseEmitter> resumedEmitterBinder) {
    boolean resumeCompleted =
        resume != null
            && resume.generationId() != null
            && !resume.generationId().isBlank()
            && tryResume(
                currentUser,
                requestedSessionId,
                emitter,
                resume,
                aiSessionService,
                aiStreamRegistry,
                eventWriter,
                resumedEmitterBinder);
    return resumeCompleted;
  }

  @SuppressWarnings("PMD.OnlyOneReturn") // 3 处守卫早返回各带「发错误事件 + complete」副作用，单出口化需深嵌套
  private static boolean tryResume(
      RoleAO currentUser,
      Long sessionId,
      SseEmitter emitter,
      AiChatResume resume,
      AiSessionService aiSessionService,
      AiStreamRegistry aiStreamRegistry,
      AiChatSseEventWriter eventWriter,
      BiConsumer<AiStreamRegistry.ActiveStream, SseEmitter> resumedEmitterBinder) {
    Long userId = currentUser == null ? null : currentUser.getId();
    if (sessionId == null || aiSessionService.getOwnedSession(sessionId, userId) == null) {
      eventWriter.sendError(emitter, "UNAUTHORIZED", "会话不存在或无权访问");
      emitter.complete();
      return true;
    }
    AiStreamRegistry.ActiveStream activeStream =
        aiStreamRegistry.getByGenerationId(resume.generationId());
    if (activeStream == null || !sessionId.equals(activeStream.getSessionId())) {
      eventWriter.sendError(emitter, "RESUME_UNAVAILABLE", "会话输出已不在缓冲区，请查看已生成的回答");
      emitter.complete();
      return true;
    }
    boolean resumed;
    synchronized (activeStream) {
      if (resumedEmitterBinder != null && !activeStream.isFinished()) {
        resumedEmitterBinder.accept(activeStream, emitter);
      }
      resumed = eventWriter.resume(activeStream, emitter, resume.lastEventId());
    }
    if (!resumed) {
      eventWriter.sendError(emitter, "RESUME_UNAVAILABLE", "会话输出已不在缓冲区，请查看已生成的回答");
      emitter.complete();
    }
    return true;
  }

  static Long parseSessionId(
      String sessionId, SseEmitter emitter, AiChatSseEventWriter eventWriter) {
    Long result = null;
    if (sessionId != null && !sessionId.isBlank()) {
      try {
        result = Long.valueOf(sessionId);
      } catch (NumberFormatException ignored) {
        eventWriter.sendError(emitter, "PARAM_INVALID", "sessionId 必须是数字");
        emitter.complete();
        result = null;
      }
    }
    return result;
  }

  /** 定位消息列表中最后一条有文本的用户消息；不存在返回空串。 */
  static String lastUserMessage(List<Message> messages) {
    String result = null;
    for (int index = messages.size() - 1; index >= 0 && result == null; index--) {
      Message message = messages.get(index);
      if (message instanceof org.springframework.ai.chat.messages.UserMessage userMessage
          && userMessage.getText() != null) {
        result = userMessage.getText();
      }
    }
    return result == null ? "" : result;
  }

  /** 图片资料块恒定注入；KB 开关不影响图片理解。 */
  static String toImageContextPrompt(AiChatImageUnderstandingService.UnderstandingContext context) {
    return com.slz.crm.server.ai.FinalContextAssembler.toImageContextPrompt(context);
  }

  /* 消息内容空校验：为空发 PARAM_INVALID 错误事件并 complete 会话 */
  static boolean rejectIfBlankMessage(
      AssistantChatRequest request, SseEmitter emitter, AiChatSseEventWriter eventWriter) {
    boolean rejected = request.message() == null || request.message().isBlank();
    if (rejected) {
      eventWriter.sendError(emitter, "PARAM_INVALID", "消息内容不能为空");
      emitter.complete();
    }
    return rejected;
  }

  /** 限流检查：未取得令牌发 RATE_LIMITED 错误事件并 complete 会话 */
  static boolean rejectIfRateLimited(
      Long userId,
      SseEmitter emitter,
      AiChatSseEventWriter eventWriter,
      AiRateLimiter aiRateLimiter) {
    boolean rejected = !aiRateLimiter.tryAcquire(userId);
    if (rejected) {
      eventWriter.sendError(emitter, "RATE_LIMITED", "操作过于频繁，请稍后再试");
      emitter.complete();
    }
    return rejected;
  }

  /** 已归档会话检查：发 SESSION_ARCHIVED 错误事件并 complete 会话 */
  static boolean rejectIfArchived(
      AiSessionEntity session, SseEmitter emitter, AiChatSseEventWriter eventWriter) {
    boolean archived = session.getStatus() != null && session.getStatus() == 0;
    if (archived) {
      eventWriter.sendError(emitter, "SESSION_ARCHIVED", "会话已归档，请新建会话");
      emitter.complete();
    }
    return archived;
  }

  /**
   * 频次限流 + Token 预算合并前置检查（wire-built-unfinished-infra 任务 1.2）：任一未通过即发对应错误事件并 complete 会话。合并入口使
   * doStreamChat 守卫链零增分支（PMD CyclomaticComplexity 口径）。
   */
  static boolean rejectIfThrottled(
      AiRateLimiter aiRateLimiter,
      TokenBudgetService tokenBudgetService,
      Long userId,
      SseEmitter emitter,
      AiChatSseEventWriter eventWriter) {
    return rejectIfRateLimited(userId, emitter, eventWriter, aiRateLimiter)
        || rejectIfBudgetExceeded(tokenBudgetService, userId, emitter, eventWriter);
  }

  /**
   * 内容安全拦截呈现（wire-built-unfinished-infra 任务 1.2）：发 CONTENT_BLOCKED 错误事件并 complete 会话， 与 rejectIf*
   * 家族同构；拦截明细已由 evaluate 落 platform_content_security_event 审计，此处 WARN 留运行痕。
   */
  static void rejectContentBlocked(
      SseEmitter emitter, AiChatSseEventWriter eventWriter, ContentRiskBlockedException exception) {
    LOG.warn("AI chat input blocked by content security: {}", exception.getMessage());
    eventWriter.sendError(emitter, "CONTENT_BLOCKED", exception.getMessage());
    emitter.complete();
  }

  /**
   * Token 预算检查（wire-built-unfinished-infra 任务 1.2）：超限发 TOKEN_BUDGET_EXCEEDED 错误事件并 complete
   * 会话，与频次限流同构的既有配额拒绝语义；实际用量仍由流终 recordTokenUsage 上报（先查后扣）。
   *
   * <p>预算服务缺席（手工装配单测）或 userId 缺席时空跳过。预估 token 未知时传 0，只检查当前周期已落账用量是否达到上限。
   */
  static boolean rejectIfBudgetExceeded(
      TokenBudgetService tokenBudgetService,
      Long userId,
      SseEmitter emitter,
      AiChatSseEventWriter eventWriter) {
    boolean rejected = false;
    if (tokenBudgetService != null && userId != null) {
      TokenBudgetDecision decision =
          tokenBudgetService.check(
              new TokenBudgetRequest(
                  TokenBudgetScope.USER, "user:" + userId, TokenUsageType.CHAT, 0L));
      if (!decision.allowed()) {
        eventWriter.sendError(
            emitter,
            decision.reason(),
            "Token 预算已用尽，请稍后再试（建议 " + decision.retryAfterSeconds() + " 秒后重试）");
        emitter.complete();
        rejected = true;
      }
    }
    return rejected;
  }

  static TurnExecutionBudget buildTurnBudget(String generationId, AiProperties aiProperties) {
    long totalSeconds =
        aiProperties == null
                || aiProperties.getTotalTimeoutSeconds() == null
                || aiProperties.getTotalTimeoutSeconds() <= 0
            ? 180L
            : aiProperties.getTotalTimeoutSeconds().longValue();
    int maxModel =
        aiProperties == null
                || aiProperties.getMaxModelCalls() == null
                || aiProperties.getMaxModelCalls() <= 0
            ? 14
            : aiProperties.getMaxModelCalls();
    int maxTools =
        aiProperties == null
                || aiProperties.getMaxToolCalls() == null
                || aiProperties.getMaxToolCalls() < 0
            ? 10
            : aiProperties.getMaxToolCalls();
    int maxDup =
        aiProperties == null
                || aiProperties.getDuplicateReadMaxCorrections() == null
                || aiProperties.getDuplicateReadMaxCorrections() < 0
            ? 1
            : aiProperties.getDuplicateReadMaxCorrections();
    return TurnExecutionBudget.create(generationId, totalSeconds, maxModel, maxTools, maxDup);
  }

  static boolean reserveTurnTokenBudget(
      TokenBudgetService tokenBudgetService,
      AiProperties aiProperties,
      Environment environment,
      Long userId,
      String generationId,
      int estimatedInputTokens,
      SseEmitter emitter,
      AiChatSseEventWriter eventWriter) {
    boolean allowed = true;
    if (tokenBudgetService != null && userId != null) {
      long allowedOutput = resolveAllowedOutputTokens(aiProperties, environment);
      long estimatedTotal = Math.max(0L, estimatedInputTokens) + allowedOutput;
      TokenBudgetDecision decision =
          tokenBudgetService.reserve(
              generationId,
              new TokenBudgetRequest(
                  TokenBudgetScope.USER, "user:" + userId, TokenUsageType.CHAT, estimatedTotal));
      if (!decision.allowed()) {
        eventWriter.sendError(
            emitter,
            decision.reason(),
            "Token 预算已用尽，请稍后再试（建议 " + decision.retryAfterSeconds() + " 秒后重试）");
        emitter.complete();
        allowed = false;
      }
    }
    return allowed;
  }

  private static long resolveAllowedOutputTokens(
      AiProperties aiProperties, Environment environment) {
    Integer prop = aiProperties == null ? null : aiProperties.getBudgetEstimatedOutputTokens();
    long result =
        prop != null && prop > 0
            ? prop.longValue()
            : environment.getProperty("spring.ai.chat.options.max-tokens", Long.class, 2048L);
    return Math.max(0L, result);
  }
}
