package com.slz.crm.server.ai;

import com.slz.crm.platform.resilience.TurnExecutionDeadlineHolder;
import com.slz.crm.pojo.dto.ai.AiDraftResult;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.springframework.ai.chat.metadata.Usage;

/**
 * 单轮生成的共享执行预算与运行时账本。
 *
 * <p>在一次聊天请求入口随 {@code generationId} 创建，贯穿主模型、多轮工具调用、零输出连接重试、 备用模型降级与 SSE
 * 断线续传：共享同一总墙钟截止时间、模型调用上限、工具调用上限与连续重复读检测。
 */
public final class TurnExecutionBudget {

  public static final String REASON_TOTAL_TIMEOUT = "TOTAL_TIMEOUT";
  public static final String REASON_MAX_MODEL_CALLS = "MAX_MODEL_CALLS";
  public static final String REASON_MAX_TOOL_CALLS = "MAX_TOOL_CALLS";
  public static final String REASON_DUPLICATE_TOOL_LOOP = "DUPLICATE_TOOL_LOOP";

  /** 连续重复读调用判定结果。 */
  public enum DuplicateReadDecision {
    ALLOW,
    CORRECT_ONCE,
    STOP_DISPATCH
  }

  private final String generationId;
  private final long deadlineNanos;
  private final int maxModelCalls;
  private final int maxToolCalls;
  private final int maxDuplicateReadCorrections;

  private final AtomicInteger modelCallsUsed = new AtomicInteger(0);
  private final AtomicInteger toolCallsUsed = new AtomicInteger(0);
  private final AtomicInteger duplicateReadCorrections = new AtomicInteger(0);
  private final AtomicBoolean toolDispatchStopped = new AtomicBoolean(false);
  private final AtomicBoolean cancelled = new AtomicBoolean(false);
  private final AtomicReference<String> stopReason = new AtomicReference<>();

  private final Object duplicateLock = new Object();
  private String lastReadSignature;
  private boolean lastReadCorrected;
  private final TurnExecutionUsageLedger usageLedger = new TurnExecutionUsageLedger();

  private TurnExecutionBudget(
      String generationId,
      long totalTimeoutMillis,
      int maxModelCalls,
      int maxToolCalls,
      int maxDuplicateReadCorrections) {
    this.generationId = generationId == null ? "" : generationId;
    this.deadlineNanos =
        System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(1L, totalTimeoutMillis));
    this.maxModelCalls = Math.max(1, maxModelCalls);
    this.maxToolCalls = Math.max(0, maxToolCalls);
    this.maxDuplicateReadCorrections = Math.max(0, maxDuplicateReadCorrections);
  }

  public static TurnExecutionBudget create(
      String generationId,
      long totalTimeoutSeconds,
      int maxModelCalls,
      int maxToolCalls,
      int maxDuplicateReadCorrections) {
    return new TurnExecutionBudget(
        generationId,
        TimeUnit.SECONDS.toMillis(Math.max(1L, totalTimeoutSeconds)),
        maxModelCalls,
        maxToolCalls,
        maxDuplicateReadCorrections);
  }

  public static TurnExecutionBudget withMillis(
      String generationId,
      long totalTimeoutMillis,
      int maxModelCalls,
      int maxToolCalls,
      int maxDuplicateReadCorrections) {
    return new TurnExecutionBudget(
        generationId, totalTimeoutMillis, maxModelCalls, maxToolCalls, maxDuplicateReadCorrections);
  }

  public String generationId() {
    return generationId;
  }

  public long deadlineNanos() {
    return deadlineNanos;
  }

  public boolean isDeadlineExpired() {
    return System.nanoTime() >= deadlineNanos;
  }

  public long remainingDeadlineMillis() {
    return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
  }

  public int modelCallsUsed() {
    return modelCallsUsed.get();
  }

  public int maxModelCalls() {
    return maxModelCalls;
  }

  public int toolCallsUsed() {
    return toolCallsUsed.get();
  }

  public int maxToolCalls() {
    return maxToolCalls;
  }

  public int remainingModelCalls() {
    return Math.max(0, maxModelCalls - modelCallsUsed.get());
  }

  public int remainingToolCalls() {
    return Math.max(0, maxToolCalls - toolCallsUsed.get());
  }

  /** 原子检查截止时间并申请 1 次模型调用额度；失败时记录触发原因。 */
  public boolean tryAcquireModelCall() {
    boolean acquired = false;
    if (!cancelled.get()) {
      if (isDeadlineExpired()) {
        stopReason.compareAndSet(null, REASON_TOTAL_TIMEOUT);
      } else {
        acquired =
            incrementWithinLimit(modelCallsUsed, maxModelCalls, REASON_MAX_MODEL_CALLS, false);
      }
    }
    return acquired;
  }

  /** 派发前原子检查并扣减 1 次工具调用额度（覆盖单响应批量 tool_calls）。 */
  public boolean tryAcquireToolCall() {
    boolean acquired = false;
    if (!cancelled.get() && !toolDispatchStopped.get()) {
      if (isDeadlineExpired()) {
        stopToolDispatch(REASON_TOTAL_TIMEOUT);
      } else {
        acquired = incrementWithinLimit(toolCallsUsed, maxToolCalls, REASON_MAX_TOOL_CALLS, true);
      }
    }
    return acquired;
  }

  private boolean incrementWithinLimit(
      AtomicInteger counter, int limit, String reason, boolean stopToolsOnExhausted) {
    boolean acquired = false;
    while (true) {
      int current = counter.get();
      if (current >= limit) {
        if (stopToolsOnExhausted) {
          stopToolDispatch(reason);
        } else {
          stopReason.compareAndSet(null, reason);
        }
        break;
      }
      if (counter.compareAndSet(current, current + 1)) {
        acquired = true;
        break;
      }
    }
    return acquired;
  }

  /** 按工具名与规范化参数检测连续无进展重复读调用，允许一次有界纠偏，仍重复则停止派发。 */
  public DuplicateReadDecision evaluateConsecutiveRead(String toolName, String canonicalArgs) {
    String signature = toolName + "::" + canonicalArgs;
    DuplicateReadDecision decision;
    synchronized (duplicateLock) {
      if (!signature.equals(lastReadSignature)) {
        lastReadSignature = signature;
        lastReadCorrected = false;
        decision = DuplicateReadDecision.ALLOW;
      } else if (!lastReadCorrected
          && duplicateReadCorrections.get() < maxDuplicateReadCorrections) {
        duplicateReadCorrections.incrementAndGet();
        lastReadCorrected = true;
        decision = DuplicateReadDecision.CORRECT_ONCE;
      } else {
        stopToolDispatch(REASON_DUPLICATE_TOOL_LOOP);
        decision = DuplicateReadDecision.STOP_DISPATCH;
      }
    }
    return decision;
  }

  public void resetConsecutiveReadIfDifferent(String signature) {
    synchronized (duplicateLock) {
      if (!signature.equals(lastReadSignature)) {
        lastReadSignature = signature;
        lastReadCorrected = false;
      }
    }
  }

  public void stopToolDispatch(String reason) {
    toolDispatchStopped.set(true);
    stopReason.compareAndSet(null, reason);
  }

  public boolean isToolDispatchStopped() {
    return toolDispatchStopped.get();
  }

  public String stopReason() {
    return stopReason.get();
  }

  public boolean canFallback() {
    return !cancelled.get() && !isDeadlineExpired() && modelCallsUsed.get() < maxModelCalls;
  }

  public TurnExecutionUsageLedger.StepUsageTracker startModelStepUsage() {
    return usageLedger.startModelStepUsage();
  }

  public void updateActiveStepUsage(Usage usage) {
    usageLedger.updateActiveStepUsage(usage);
  }

  public void commitStepUsage(TurnExecutionUsageLedger.StepUsageTracker tracker, Usage fallback) {
    usageLedger.commitStepUsage(tracker, fallback);
  }

  public Usage accumulatedUsageSnapshot() {
    return usageLedger.accumulatedUsageSnapshot();
  }

  public void addToolEvidence(String toolName, String summary) {
    usageLedger.addToolEvidence(toolName, summary);
  }

  public List<String> toolEvidenceSnippets() {
    return usageLedger.toolEvidenceSnippets();
  }

  public AiDraftResult computeDraftIdempotently(String key, Supplier<AiDraftResult> supplier) {
    return usageLedger.computeDraftIdempotently(key, supplier);
  }

  public void registerScope(TurnExecutionDeadlineHolder.DeadlineScope scope) {
    usageLedger.registerScope(scope, cancelled.get());
  }

  public void unregisterScope(TurnExecutionDeadlineHolder.DeadlineScope scope) {
    usageLedger.unregisterScope(scope);
  }

  public void cancelAllActive() {
    cancelled.set(true);
    usageLedger.cancelAllActive();
  }

  public boolean isCancelled() {
    return cancelled.get();
  }

  /** 精确保留 long 累计值并兼容 Spring AI {@link Usage} 接口。 */
  public record AggregatedUsage(
      Integer promptTokens,
      Integer completionTokens,
      Integer totalTokens,
      long exactPromptTokens,
      long exactCompletionTokens,
      long exactTotalTokens)
      implements Usage {

    @Override
    public Integer getPromptTokens() {
      return promptTokens;
    }

    @Override
    public Integer getCompletionTokens() {
      return completionTokens;
    }

    @Override
    public Integer getTotalTokens() {
      return totalTokens;
    }

    @Override
    public Object getNativeUsage() {
      return null;
    }
  }
}
