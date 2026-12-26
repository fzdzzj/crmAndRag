package com.slz.crm.platform.contract;

/**
 * 记忆旁路执行器契约：提供“队列满即拒绝”的异步提交语义，避免旁路加工阻塞主对话链路。
 *
 * <p>实现需传播 traceId 与 UserContext；单飞去重由调用方按会话 CAS 保证。
 */
public interface BypassTaskExecutor {

  /**
   * 尝试提交旁路任务，不阻塞调用线程。
   *
   * @param task 任务体（通常包装了记忆加工逻辑）
   * @return true=已入队；false=队列满或执行器已关闭，调用方应降级跳过
   */
  boolean tryExecute(Runnable task);
}
