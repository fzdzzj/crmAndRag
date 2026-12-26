package com.slz.crm.platform.resilience;

/**
 * 依赖失败后的泛型恢复策略接口，用于隔离平台治理语义与具体业务实体模型。
 *
 * @param <T> 业务目标对象（如上传文件实体）
 * @param <R> 恢复动作结果或状态
 */
public interface DependencyRecoveryPolicy<T, R> {

  /**
   * 处理可恢复失败。
   *
   * @param target 业务目标对象
   * @param error 依赖失败异常
   * @return 恢复动作结果
   */
  R onRecoverableFailure(T target, DependencyUnavailableException error);

  /**
   * 处理不可恢复失败。
   *
   * @param target 业务目标对象
   * @param error 原始异常
   * @return 失败落地结果
   */
  R onPermanentFailure(T target, Throwable error);
}
