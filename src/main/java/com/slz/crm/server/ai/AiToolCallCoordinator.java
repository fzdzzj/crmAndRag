package com.slz.crm.server.ai;

import com.slz.crm.common.untils.BaseUnit;
import com.slz.crm.platform.resilience.TurnExecutionDeadlineHolder;
import com.slz.crm.pojo.ao.RoleAO;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;

/**
 * 显式有界工具派发协调器。
 *
 * <p>按单轮共享 {@link TurnExecutionBudget} 串行派发一批 tool_calls， 执行派发前原子额度检查、连续重复读检测纠偏与剩余总截止时间下传。
 */
@Slf4j
final class AiToolCallCoordinator {

  private static final ExecutorService TOOL_EXECUTOR =
      Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("ai-tool-exec-", 0).factory());

  /** 批量工具执行结果。 */
  record BatchExecutionResult(
      List<ToolResponseMessage.ToolResponse> responses,
      boolean stopToolDispatch,
      boolean deadlineExpired) {}

  BatchExecutionResult executeBatch(
      List<AssistantMessage.ToolCall> toolCalls,
      List<ToolCallback> toolCallbacks,
      Map<String, Object> toolContextMap,
      TurnExecutionBudget budget,
      RoleAO currentUser) {
    Map<String, ToolCallback> callbackByName = indexCallbacks(toolCallbacks);
    List<ToolResponseMessage.ToolResponse> responses = new ArrayList<>(toolCalls.size());
    boolean stopDispatch = false;
    boolean deadlineExpired = false;

    for (AssistantMessage.ToolCall call : toolCalls) {
      if (budget.isCancelled()) {
        stopDispatch = true;
        break;
      }
      if (budget.isDeadlineExpired()) {
        budget.stopToolDispatch(TurnExecutionBudget.REASON_TOTAL_TIMEOUT);
        stopDispatch = true;
        deadlineExpired = true;
        responses.add(skippedResponse(call, "本轮执行已达到总截止时间，停止继续调用工具。"));
        continue;
      }
      if (stopDispatch || !budget.tryAcquireToolCall()) {
        stopDispatch = true;
        responses.add(skippedResponse(call, "本轮工具调用次数已达上限，停止继续调用工具，请基于已有资料直接作答。"));
        continue;
      }

      ToolStepOutcome stepOutcome =
          dispatchSingleCall(call, callbackByName, toolContextMap, budget, currentUser);
      responses.add(stepOutcome.response());
      if (stepOutcome.stopDispatch()) {
        stopDispatch = true;
      }
      if (stepOutcome.deadlineExpired()) {
        stopDispatch = true;
        deadlineExpired = true;
      }
    }

    return new BatchExecutionResult(
        List.copyOf(responses), stopDispatch || budget.isToolDispatchStopped(), deadlineExpired);
  }

  private ToolStepOutcome dispatchSingleCall(
      AssistantMessage.ToolCall call,
      Map<String, ToolCallback> callbackByName,
      Map<String, Object> toolContextMap,
      TurnExecutionBudget budget,
      RoleAO currentUser) {
    String toolName = call.name();
    String canonicalArgs = CanonicalJsonSupport.canonicalize(call.arguments());
    ToolStepOutcome outcome = checkDuplicateRead(call, toolName, canonicalArgs, budget);
    if (outcome == null) {
      ToolCallback callback = callbackByName.get(toolName);
      if (callback == null) {
        outcome =
            new ToolStepOutcome(
                new ToolResponseMessage.ToolResponse(
                    call.id(), toolName, "{\"error\":\"未授权或不存在的工具: " + toolName + "\"}"),
                false,
                false);
      } else {
        outcome = executeSingleTool(call, callback, toolContextMap, budget, currentUser);
        if (!outcome.deadlineExpired()) {
          budget.addToolEvidence(toolName, outcome.response().responseData());
        }
      }
    }
    return outcome;
  }

  private ToolStepOutcome checkDuplicateRead(
      AssistantMessage.ToolCall call,
      String toolName,
      String canonicalArgs,
      TurnExecutionBudget budget) {
    ToolStepOutcome outcome = null;
    if (isDraftTool(toolName)) {
      budget.resetConsecutiveReadIfDifferent("DRAFT::" + toolName + "::" + canonicalArgs);
    } else {
      TurnExecutionBudget.DuplicateReadDecision duplicateDecision =
          budget.evaluateConsecutiveRead(toolName, canonicalArgs);
      if (duplicateDecision == TurnExecutionBudget.DuplicateReadDecision.CORRECT_ONCE) {
        outcome =
            new ToolStepOutcome(
                new ToolResponseMessage.ToolResponse(
                    call.id(),
                    toolName,
                    "{\"notice\":\"检测到连续重复调用 "
                        + toolName
                        + " 且参数完全相同，请不要重复相同查询；请修改查询参数或直接基于已有结果回答用户。\"}"),
                false,
                false);
      } else if (duplicateDecision == TurnExecutionBudget.DuplicateReadDecision.STOP_DISPATCH) {
        outcome =
            new ToolStepOutcome(
                skippedResponse(call, "同一工具和参数在纠偏后仍连续重复，已停止派发工具，请直接基于已有结果回答用户。"), true, false);
      }
    }
    return outcome;
  }

  private ToolStepOutcome executeSingleTool(
      AssistantMessage.ToolCall call,
      ToolCallback callback,
      Map<String, Object> toolContextMap,
      TurnExecutionBudget budget,
      RoleAO currentUser) {
    long remainingMillis = budget.remainingDeadlineMillis();
    ToolStepOutcome outcome;
    if (remainingMillis <= 0L) {
      budget.stopToolDispatch(TurnExecutionBudget.REASON_TOTAL_TIMEOUT);
      outcome = new ToolStepOutcome(skippedResponse(call, "本轮执行已达到总截止时间，取消执行工具。"), true, true);
    } else {
      outcome =
          awaitToolFuture(call, callback, toolContextMap, budget, currentUser, remainingMillis);
    }
    return outcome;
  }

  private ToolStepOutcome awaitToolFuture(
      AssistantMessage.ToolCall call,
      ToolCallback callback,
      Map<String, Object> toolContextMap,
      TurnExecutionBudget budget,
      RoleAO currentUser,
      long remainingMillis) {
    TurnExecutionDeadlineHolder.DeadlineScope outerScope =
        new TurnExecutionDeadlineHolder.DeadlineScope(budget.deadlineNanos());
    budget.registerScope(outerScope);
    Future<String> future =
        submitToolTask(call, callback, toolContextMap, budget, currentUser, outerScope);
    ToolStepOutcome outcome;
    try {
      String output = future.get(remainingMillis, TimeUnit.MILLISECONDS);
      outcome =
          new ToolStepOutcome(
              new ToolResponseMessage.ToolResponse(
                  call.id(), call.name(), output == null ? "" : output),
              false,
              false);
    } catch (TimeoutException timeoutException) {
      outerScope.cancel();
      future.cancel(true);
      budget.stopToolDispatch(TurnExecutionBudget.REASON_TOTAL_TIMEOUT);
      log.warn("工具 {} 执行超时（剩余预算 {}ms），已中断底层调用", call.name(), remainingMillis);
      outcome = new ToolStepOutcome(skippedResponse(call, "工具执行超过单轮总截止时间，已中止并收尾。"), true, true);
    } catch (InterruptedException interruptedException) {
      outerScope.cancel();
      future.cancel(true);
      Thread.currentThread().interrupt();
      budget.stopToolDispatch(TurnExecutionBudget.REASON_TOTAL_TIMEOUT);
      outcome = new ToolStepOutcome(skippedResponse(call, "工具执行被取消或中断。"), true, true);
    } catch (ExecutionException executionException) {
      Throwable cause = executionException.getCause();
      String message = cause == null || cause.getMessage() == null ? "执行失败" : cause.getMessage();
      log.warn("工具 {} 执行异常: {}", call.name(), message, cause);
      outcome =
          new ToolStepOutcome(
              new ToolResponseMessage.ToolResponse(
                  call.id(), call.name(), "{\"error\":\"" + sanitizeJson(message) + "\"}"),
              false,
              false);
    } finally {
      budget.unregisterScope(outerScope);
    }
    return outcome;
  }

  private Future<String> submitToolTask(
      AssistantMessage.ToolCall call,
      ToolCallback callback,
      Map<String, Object> toolContextMap,
      TurnExecutionBudget budget,
      RoleAO currentUser,
      TurnExecutionDeadlineHolder.DeadlineScope outerScope) {
    Map<String, String> mdcSnapshot = MDC.getCopyOfContextMap();
    return TOOL_EXECUTOR.submit(
        () -> {
          if (mdcSnapshot != null) {
            MDC.setContextMap(mdcSnapshot);
          }
          if (currentUser != null) {
            BaseUnit.setCurrentRole(currentUser);
          }
          TurnExecutionDeadlineHolder.DeadlineScope prev =
              TurnExecutionDeadlineHolder.enter(budget.deadlineNanos());
          TurnExecutionDeadlineHolder.DeadlineScope currentThreadScope =
              TurnExecutionDeadlineHolder.current();
          budget.registerScope(currentThreadScope);
          Runnable outerLink = currentThreadScope == null ? null : currentThreadScope::cancel;
          if (outerLink != null) {
            outerScope.registerCancelHook(outerLink);
          }
          try {
            String arguments = call.arguments() == null ? "{}" : call.arguments();
            return callback.call(arguments, new ToolContext(toolContextMap));
          } finally {
            if (outerLink != null) {
              outerScope.unregisterCancelHook(outerLink);
            }
            budget.unregisterScope(currentThreadScope);
            TurnExecutionDeadlineHolder.exit(prev);
            BaseUnit.removeCurrentId();
            MDC.clear();
          }
        });
  }

  private Map<String, ToolCallback> indexCallbacks(List<ToolCallback> toolCallbacks) {
    Map<String, ToolCallback> map = new LinkedHashMap<>();
    if (toolCallbacks != null) {
      for (ToolCallback callback : toolCallbacks) {
        if (callback != null && callback.getToolDefinition() != null) {
          map.put(callback.getToolDefinition().name(), callback);
        }
      }
    }
    return map;
  }

  private static boolean isDraftTool(String toolName) {
    return toolName != null && toolName.startsWith("create") && toolName.endsWith("Draft");
  }

  private static ToolResponseMessage.ToolResponse skippedResponse(
      AssistantMessage.ToolCall call, String reason) {
    return new ToolResponseMessage.ToolResponse(
        call.id(), call.name(), "{\"stopped\":true,\"reason\":\"" + sanitizeJson(reason) + "\"}");
  }

  private static String sanitizeJson(String text) {
    return text == null ? "" : text.replace("\\", "\\\\").replace("\"", "\\\"");
  }

  private record ToolStepOutcome(
      ToolResponseMessage.ToolResponse response, boolean stopDispatch, boolean deadlineExpired) {}
}
