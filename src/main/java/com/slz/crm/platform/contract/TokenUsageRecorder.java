package com.slz.crm.platform.contract;

/** Token 计量统一上报入口：所有模型调用场景共用，实现不得抛异常打断业务流但须记录告警日志。 */
public interface TokenUsageRecorder {

  /**
   * 上报一次模型调用计量。
   *
   * @param record 计量明细；type/success 必填，token 数允许为 null（Provider 未返回）
   */
  void record(TokenUsageRecord record);
}
