package com.slz.crm.platform.health;

import jakarta.annotation.PostConstruct;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthContributor;
import org.springframework.boot.actuate.health.HealthContributorRegistry;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.actuate.health.Status;
import org.springframework.stereotype.Component;

/**
 * 启动期依赖 Fail-Fast 校验：容器 refresh 期按 {@code readiness} 指示器探测必需依赖，超时或非 UP 直接阻断启动。
 *
 * <p>memory/in-memory provider 自动跳过对应外部依赖校验；{@code HealthContributorRegistry} 缺省时告警放行，避免关闭 actuator
 * 后无法启动。
 */
@Component
public class FailFastValidator {

  /** 组件名与 readiness 分组（{@code management.endpoint.health.group.readiness.include}）逐字一致。 */
  static final String DB_COMPONENT = "db";

  static final String VECTOR_STORE_COMPONENT = "vectorStore";
  static final String MINIO_COMPONENT = "minio";
  private static final Logger LOG = LoggerFactory.getLogger(FailFastValidator.class);
  private static final String QDRANT_PROVIDER = "qdrant";
  private static final String MINIO_PROVIDER = "minio";

  private final ObjectProvider<HealthContributorRegistry> registryProvider;
  private final String vectorStoreProvider;
  private final String storageProvider;
  private final long dependencyTimeoutMs;

  public FailFastValidator(
      ObjectProvider<HealthContributorRegistry> registryProvider,
      @Value("${rag.vector-store.provider:qdrant}") String vectorStoreProvider,
      @Value("${knowledge.storage.provider:minio}") String storageProvider,
      @Value("${app.dependency.health-timeout-ms:3000}") long dependencyTimeoutMs) {
    this.registryProvider = registryProvider;
    this.vectorStoreProvider = vectorStoreProvider;
    this.storageProvider = storageProvider;
    this.dependencyTimeoutMs = dependencyTimeoutMs;
  }

  /** 依赖清单：必需组件（MySQL）恒校验，Qdrant/MinIO 由 provider 配置决定是否必需。 */
  private List<Dependency> dependencies() {
    return List.of(
        new Dependency("MySQL 数据库", DB_COMPONENT, true),
        new Dependency(
            "Qdrant 向量库",
            VECTOR_STORE_COMPONENT,
            QDRANT_PROVIDER.equalsIgnoreCase(vectorStoreProvider.strip())),
        new Dependency(
            "MinIO 对象存储",
            MINIO_COMPONENT,
            MINIO_PROVIDER.equalsIgnoreCase(storageProvider.strip())));
  }

  @PostConstruct
  @SuppressWarnings("PMD.AvoidCatchingGenericException") // 启动fail-fast边界：多依赖健康校验多源，失败上抛阻止启动
  public void validateDependencies() {
    HealthContributorRegistry registry = registryProvider.getIfAvailable();
    if (registry == null) {
      LOG.warn("fail-fast skipped elapsedMs=0 reason=HealthContributorRegistry-absent");
      return;
    }
    List<Dependency> dependencies = dependencies();
    long start = System.nanoTime();
    try {
      for (Dependency dependency : dependencies) {
        validate(registry, dependency);
      }
    } catch (RuntimeException exception) {
      LOG.error(
          "fail-fast validation failed elapsedMs={} budgetMs={} reason={}",
          elapsedMs(start),
          dependencyTimeoutMs,
          exception.getMessage());
      throw exception;
    }
    LOG.info(
        "fail-fast validation passed elapsedMs={} budgetMs={} validated={}",
        elapsedMs(start),
        dependencyTimeoutMs,
        dependencies.stream().filter(Dependency::required).map(Dependency::component).toList());
  }

  private void validate(HealthContributorRegistry registry, Dependency dependency) {
    boolean up = false;
    if (!dependency.required()) {
      LOG.info("fail-fast skipped component={} reason=provider-disabled", dependency.component());
    } else {
      HealthIndicator indicator = asIndicator(registry.getContributor(dependency.component()));
      if (indicator == null) {
        throw new IllegalStateException(
            dependency.displayName()
                + "健康指示器未装配：component="
                + dependency.component()
                + " 不在 HealthContributorRegistry 中（客户端 Bean 未创建或该健康组件被关闭），禁止带病启动");
      }
      Health health = probeWithinBudget(indicator, dependency);
      Status status = health.getStatus();
      up = Status.UP.equals(status);
      if (!up) {
        throw new IllegalStateException(
            dependency.displayName()
                + (Status.DOWN.equals(status) ? "不可达" : "状态异常")
                + "：component="
                + dependency.component()
                + ", status="
                + status.getCode()
                + ", details="
                + health.getDetails());
      }
    }
  }

  /** 单次探测包在独立线程里跑，超时即判失败——指示器本身没有超时能力（Hikari 30s、MinIO 无超时）。 */
  private Health probeWithinBudget(HealthIndicator indicator, Dependency dependency) {
    ExecutorService executor =
        Executors.newSingleThreadExecutor(
            runnable -> {
              Thread thread = new Thread(runnable, "fail-fast-" + dependency.component());
              thread.setDaemon(true);
              return thread;
            });
    Future<Health> future = executor.submit(indicator::health);
    try {
      return future.get(dependencyTimeoutMs, TimeUnit.MILLISECONDS);
    } catch (TimeoutException exception) {
      throw new IllegalStateException(
          dependency.displayName()
              + "连接失败：健康检查超时 "
              + dependencyTimeoutMs
              + "ms 未响应，component="
              + dependency.component(),
          exception);
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(
          dependency.displayName() + "连接失败：健康检查被中断，component=" + dependency.component(), exception);
    } catch (ExecutionException exception) {
      throw new IllegalStateException(
          dependency.displayName()
              + "连接失败：健康检查抛出异常，component="
              + dependency.component()
              + "，cause="
              + exception.getCause(),
          exception);
    } finally {
      executor.shutdownNow();
    }
  }

  private static HealthIndicator asIndicator(HealthContributor contributor) {
    return contributor instanceof HealthIndicator indicator ? indicator : null;
  }

  private static long elapsedMs(long startNanos) {
    return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
  }

  /** 一个待校验依赖：面向人的组件名、actuator 组件名、在本次配置下是否必需。 */
  private record Dependency(String displayName, String component, boolean required) {}
}
