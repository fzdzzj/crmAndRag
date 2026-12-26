package com.slz.crm.platform.token;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Token 预算默认阈值（安全兜底）；字段声明为 {@code volatile} 以保证多线程配置热刷新可见且 64 位 {@code long} 不撕裂。 */
@Data
@Component
@ConfigurationProperties(prefix = "platform.token-budget")
public class TokenBudgetProperties {

  /** 是否启用预算拦截；默认旁路，生产启用置 true 后按用户维度先查后扣。 */
  private volatile boolean enabled = false;

  /** 每个预算维度单日总 token 上限。 */
  private volatile long dailyLimit = 100000;

  /** 每个预算维度单月总 token 上限。 */
  private volatile long monthlyLimit = 1000000;
}
