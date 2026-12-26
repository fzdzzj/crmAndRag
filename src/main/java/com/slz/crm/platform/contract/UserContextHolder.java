package com.slz.crm.platform.contract;

/** 用户身份快照的线程内持有器与跨线程传播工具，统一提供含 {@code deptId} 的身份取用、异步传播与清理语义，避免线程复用串号。 */
public final class UserContextHolder {

  private static final ThreadLocal<UserContext> HOLDER = new ThreadLocal<>();

  /** 工具类禁止实例化 */
  private UserContextHolder() {}

  /**
   * @return 当前线程的身份快照；未设置返回 {@code null}
   */
  public static UserContext current() {
    return HOLDER.get();
  }

  /**
   * 取当前身份，缺失时抛 {@link IllegalStateException}。
   *
   * @return 当前线程的身份快照
   */
  public static UserContext require() {
    UserContext context = current();
    if (context == null) {
      throw new IllegalStateException("当前线程缺少 UserContext（匿名请求已在 D8 移除，必须先由认证层注入）");
    }
    return context;
  }

  /**
   * 设置当前线程身份（仅认证拦截器 / 测试装配应调用）。
   *
   * @param context 身份快照；传 {@code null} 等价于 {@link #clear()}
   */
  public static void set(UserContext context) {
    if (context == null) {
      clear();
      return;
    }
    HOLDER.set(context);
  }

  /** 清理当前线程身份；线程池任务结束时 MUST 调用，否则复用线程会串号 */
  public static void clear() {
    HOLDER.remove();
  }

  /**
   * 在指定身份下执行任务（异步快照传播的最简形式）。
   *
   * <p>实现细节：进入时保存旧快照 → 设置新快照 → 执行 → finally 恢复旧快照， 保证“嵌套包装”也能正确回退。
   *
   * @param context 任务应使用的身份快照
   * @param action 任务体
   */
  public static void runWith(UserContext context, Runnable action) {
    UserContext previous = HOLDER.get();
    HOLDER.set(context);
    try {
      action.run();
    } finally {
      if (previous == null) {
        HOLDER.remove();
      } else {
        HOLDER.set(previous);
      }
    }
  }

  /**
   * 在指定身份下执行有返回值任务。
   *
   * @param context 任务应使用的身份快照
   * @param action 任务体
   * @param <T> 返回值类型
   * @return 任务返回值
   */
  public static <T> T callWith(UserContext context, java.util.function.Supplier<T> action) {
    UserContext previous = HOLDER.get();
    HOLDER.set(context);
    try {
      return action.get();
    } finally {
      if (previous == null) {
        HOLDER.remove();
      } else {
        HOLDER.set(previous);
      }
    }
  }

  /**
   * 把任务包装成“提交线程快照 → 执行线程恢复快照”的形式，便于直接交给线程池。
   *
   * @param action 待包装任务
   * @param <T> 返回值类型
   * @return 包装后的任务；未设置身份时执行期会抛 {@link IllegalStateException}
   */
  public static <T> java.util.function.Supplier<T> capture(java.util.function.Supplier<T> action) {
    return () -> callWith(current(), action);
  }
}
