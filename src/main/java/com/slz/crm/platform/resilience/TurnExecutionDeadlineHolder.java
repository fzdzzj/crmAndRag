package com.slz.crm.platform.resilience;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 线程级单轮执行截止时间与底层资源取消作用域（跨 platform 与 server 传播）。
 *
 * <p>用于在工具执行线程或同步模型调用线程内下传同一单轮总截止时间， 并在超时、用户取消或流接管时触发已登记的底层取消钩子（如 JDBC {@code Statement.cancel()}、
 * 阻塞调用线程中断等）。
 */
public final class TurnExecutionDeadlineHolder {

  private static final ThreadLocal<DeadlineScope> CURRENT = new ThreadLocal<>();

  private TurnExecutionDeadlineHolder() {}

  /**
   * 进入截止时间作用域；若当前线程已存在更早截止时间，则取两者较早者。
   *
   * @param deadlineNanos 单调时钟截止纳秒时间戳（{@link System#nanoTime()} 口径）
   * @return 此前作用域（可能为 null），必须在 finally 中传回 {@link #exit(DeadlineScope)}
   */
  public static DeadlineScope enter(long deadlineNanos) {
    DeadlineScope previous = CURRENT.get();
    long effectiveDeadline =
        previous == null ? deadlineNanos : Math.min(previous.deadlineNanos(), deadlineNanos);
    CURRENT.set(new DeadlineScope(effectiveDeadline));
    return previous;
  }

  /** 恢复先前的截止时间作用域，并触发当前退出作用域登记的资源清理钩子。 */
  public static void exit(DeadlineScope previous) {
    DeadlineScope exiting = CURRENT.get();
    if (exiting != null) {
      exiting.clearOnExit();
    }
    if (previous == null) {
      CURRENT.remove();
    } else {
      CURRENT.set(previous);
    }
  }

  /** 返回当前作用域（无作用域时为 null）。 */
  public static DeadlineScope current() {
    return CURRENT.get();
  }

  /** 返回当前作用域剩余毫秒数；未设置作用域返回 null；已过期或已取消返回 0。 */
  public static Long remainingMillis() {
    DeadlineScope scope = CURRENT.get();
    Long result;
    if (scope == null) {
      result = null;
    } else if (scope.isCancelled()) {
      result = 0L;
    } else {
      long remaining = TimeUnit.NANOSECONDS.toMillis(scope.deadlineNanos() - System.nanoTime());
      result = Math.max(0L, remaining);
    }
    return result;
  }

  /** 返回向上取整的剩余秒数（至少 1 秒），供仅支持秒级超时的 JDBC/HTTP 客户端使用；未设置返回 null。 */
  public static Integer remainingSecondsCeil() {
    Long millis = remainingMillis();
    Integer result;
    if (millis == null) {
      result = null;
    } else if (millis <= 0L) {
      result = 1;
    } else {
      long seconds = (millis + 999L) / 1000L;
      result = (int) Math.min(Integer.MAX_VALUE, Math.max(1L, seconds));
    }
    return result;
  }

  /** 向当前作用域注册底层资源取消钩子（若作用域已取消则立即执行）。 */
  public static Runnable registerCancelHook(Runnable hook) {
    DeadlineScope scope = CURRENT.get();
    if (scope != null && hook != null) {
      scope.registerCancelHook(hook);
    }
    return hook;
  }

  /** 注销不再需要的取消钩子（如 JDBC 语句已正常完成并关闭）。 */
  public static void unregisterCancelHook(Runnable hook) {
    DeadlineScope scope = CURRENT.get();
    if (scope != null && hook != null) {
      scope.unregisterCancelHook(hook);
    }
  }

  /** 单次执行作用域：持有截止时间与资源取消钩子。 */
  public static final class DeadlineScope {
    private final long deadlineNanos;
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final List<Runnable> cancelHooks = new CopyOnWriteArrayList<>();
    private final List<Runnable> exitCleanupHooks = new CopyOnWriteArrayList<>();

    public DeadlineScope(long deadlineNanos) {
      this.deadlineNanos = deadlineNanos;
    }

    public long deadlineNanos() {
      return deadlineNanos;
    }

    public boolean isCancelled() {
      return cancelled.get();
    }

    public void registerCancelHook(Runnable hook) {
      if (hook == null) {
        return;
      }
      if (cancelled.get()) {
        runQuietly(hook);
      } else {
        cancelHooks.add(hook);
        if (cancelled.get()) {
          cancelHooks.remove(hook);
          runQuietly(hook);
        }
      }
    }

    public void unregisterCancelHook(Runnable hook) {
      if (hook != null) {
        cancelHooks.remove(hook);
      }
    }

    public void registerExitCleanup(Runnable cleanup) {
      if (cleanup != null) {
        exitCleanupHooks.add(cleanup);
      }
    }

    public void unregisterExitCleanup(Runnable cleanup) {
      if (cleanup != null) {
        exitCleanupHooks.remove(cleanup);
      }
    }

    void clearOnExit() {
      for (Runnable cleanup : List.copyOf(exitCleanupHooks)) {
        runQuietly(cleanup);
      }
      exitCleanupHooks.clear();
      cancelHooks.clear();
    }

    /** 标记取消并触发全部已登记的底层资源收尾钩子。 */
    public void cancel() {
      if (cancelled.compareAndSet(false, true)) {
        for (Runnable hook : cancelHooks) {
          runQuietly(hook);
        }
        cancelHooks.clear();
      }
    }

    @SuppressWarnings("PMD.AvoidCatchingGenericException") // 底层取消钩子（如 Statement.cancel）可能已关闭，忽略异常
    private static void runQuietly(Runnable hook) {
      try {
        hook.run();
      } catch (RuntimeException ignored) {
        // 清理钩子不反冲业务主路径
      }
    }
  }
}
