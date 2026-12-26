package com.slz.crm.platform.health;

import com.slz.crm.platform.contract.CrmVectorStoreHealth;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.actuate.health.Status;
import org.springframework.stereotype.Component;

/**
 * 向量库健康指示器：消费 {@link CrmVectorStoreHealth} 契约（避免 platform 依赖 knowledge 实现类），非 UP 时输出
 * host/port/collection 明细，内存回退返回自定义 WARN 状态。
 */
@Component("vectorStoreHealthIndicator")
public class VectorStoreHealthIndicator implements HealthIndicator {

  /** 内存回退专用降级状态；Spring 默认聚合器不会把非标准状态作为 DOWN。 */
  static final Status WARN = new Status("WARN", "向量库处于内存回退降级状态");

  private final ObjectProvider<CrmVectorStoreHealth> vectorStoreHealthProvider;
  private final String host;
  private final int port;

  public VectorStoreHealthIndicator(
      ObjectProvider<CrmVectorStoreHealth> vectorStoreHealthProvider,
      @Value("${knowledge.qdrant.host:localhost}") String host,
      @Value("${knowledge.qdrant.port:6334}") int port) {
    this.vectorStoreHealthProvider = vectorStoreHealthProvider;
    this.host = host;
    this.port = port;
  }

  @Override
  public Health health() {
    Health result;
    CrmVectorStoreHealth storeHealth = vectorStoreHealthProvider.getIfAvailable();
    if (storeHealth == null) {
      result =
          Health.up()
              .withDetail("component", "not-configured")
              .withDetail("message", "知识库向量实现尚未接入")
              .build();
    } else if (storeHealth.inMemoryFallback()) {
      result =
          Health.status(WARN)
              .withDetail("component", storeHealth.componentName())
              .withDetail("collection", storeHealth.collectionName())
              .withDetail("inMemoryFallback", true)
              .build();
    } else {
      result = probe(storeHealth);
    }
    return result;
  }

  @SuppressWarnings("PMD.AvoidCatchingGenericException") // 健康检查边界：仓储探测外呼失败按不可达呈现不抛
  private Health probe(CrmVectorStoreHealth storeHealth) {
    String error = null;
    boolean reachable;
    try {
      reachable = storeHealth.probe();
    } catch (Exception exception) {
      reachable = false;
      error = describe(exception);
    }
    Health.Builder builder =
        (reachable ? Health.up() : Health.status(Status.DOWN))
            .withDetail("component", storeHealth.componentName())
            .withDetail("collection", storeHealth.collectionName())
            .withDetail("inMemoryFallback", false)
            .withDetail("host", host)
            .withDetail("port", port);
    if (error != null) {
      builder.withDetail("error", error);
    } else if (!reachable) {
      builder.withDetail("message", "Qdrant 集合探测失败（collectionExists 返回不可用）");
    }
    return builder.build();
  }

  private static String describe(Exception exception) {
    return exception.getClass().getName() + ": " + exception.getMessage();
  }
}
