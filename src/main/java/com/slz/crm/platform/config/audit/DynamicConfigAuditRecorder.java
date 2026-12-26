package com.slz.crm.platform.config.audit;

/**
 * 动态配置审计落点接口：通过 {@code ObjectProvider} 可选注入（无治理实现时回落到 {@link
 * NoOpDynamicConfigAuditRecorder}），且实现须线程安全。
 */
public interface DynamicConfigAuditRecorder {

  /**
   * 记录一条配置变更审计事件。
   *
   * <p>约定：实现方不得抛出运行时异常打断主流程（审计是旁路，失败应记日志降级）；
   *
   * @param event 已掩码的审计事件
   */
  void record(DynamicConfigAuditEvent event);
}
