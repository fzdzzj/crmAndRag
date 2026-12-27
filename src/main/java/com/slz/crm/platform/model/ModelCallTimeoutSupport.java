package com.slz.crm.platform.model;

import com.slz.crm.platform.resilience.TurnExecutionDeadlineHolder;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 非流式模型调用超时与单轮总截止时间下传协作类。 */
final class ModelCallTimeoutSupport {

  private static final Logger LOG = LoggerFactory.getLogger(ModelCallTimeoutSupport.class);

  private ModelCallTimeoutSupport() {}

  static <T> T callWithTimeout(
      ExecutorService executor,
      long timeoutSeconds,
      long callerGraceSeconds,
      Supplier<T> call,
      String scene) {
    Long scopeRemainingMillis = TurnExecutionDeadlineHolder.remainingMillis();
    if (scopeRemainingMillis != null && scopeRemainingMillis <= 0L) {
      throw new IllegalStateException(
          scene + " 单轮总截止时间已耗尽，放弃发起模型调用", new TimeoutException("turn deadline exceeded"));
    }
    T result;
    if (timeoutSeconds <= 0 && scopeRemainingMillis == null) {
      result = call.get();
    } else {
      long effectiveWaitMillis =
          computeEffectiveWaitMillis(timeoutSeconds, callerGraceSeconds, scopeRemainingMillis);
      result = awaitFuture(executor, call, scene, effectiveWaitMillis);
    }
    return result;
  }

  private static long computeEffectiveWaitMillis(
      long timeoutSeconds, long callerGraceSeconds, Long scopeRemainingMillis) {
    long boundMillis =
        timeoutSeconds > 0
            ? TimeUnit.SECONDS.toMillis(timeoutSeconds + callerGraceSeconds)
            : Long.MAX_VALUE;
    return scopeRemainingMillis == null ? boundMillis : Math.min(boundMillis, scopeRemainingMillis);
  }

  private static <T> T awaitFuture(
      ExecutorService executor, Supplier<T> call, String scene, long effectiveWaitMillis) {
    Future<T> future = executor.submit(call::get);
    Runnable cancelHook = TurnExecutionDeadlineHolder.registerCancelHook(() -> future.cancel(true));
    try {
      return future.get(effectiveWaitMillis, TimeUnit.MILLISECONDS);
    } catch (TimeoutException exception) {
      future.cancel(true);
      LOG.warn("{} 模型调用等待 {}ms 未返回，已中断底层调用", scene, effectiveWaitMillis);
      throw new IllegalStateException(
          scene + " 模型调用等待 " + effectiveWaitMillis + "ms 超时，已中断底层调用", exception);
    } catch (ExecutionException exception) {
      Throwable cause = exception.getCause();
      if (cause instanceof RuntimeException runtime) {
        throw runtime;
      }
      throw new IllegalStateException(scene + " 模型调用失败", cause);
    } catch (InterruptedException exception) {
      future.cancel(true);
      Thread.currentThread().interrupt();
      throw new IllegalStateException(scene + " 模型调用等待被中断", exception);
    } finally {
      TurnExecutionDeadlineHolder.unregisterCancelHook(cancelHook);
    }
  }
}
