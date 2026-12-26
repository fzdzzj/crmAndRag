package com.slz.crm.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.slz.crm.CrmApplication;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * 真启动链 Fail-Fast 验证。
 *
 * <p>用 {@link SpringApplicationBuilder} 拉起完整应用（与 {@code mvn spring-boot:run} 同一条装配链），
 * 把向量库指向必然拒绝连接的端口，断言启动在上下文 refresh 期失败且原因指名 "Qdrant 向量库不可达"。
 *
 * <p>{@code knowledge.qdrant.initialize-on-startup=false} 将验证锁定在 Fail-Fast 探测本身，避免与集合初始化的
 * 指数退避重试混淆耗时；单次依赖 ≤3s 的时间预算由 {@code
 * FailFastValidatorTest#shouldCutOffHangingProbeWithinTimeoutBudget} 与 {@code
 * scripts/fail-fast-gate.sh} 分别守护。
 */
class FailFastIntegrationIT {

  @Test
  void startupShouldFailWithQdrantReasonWhenVectorStoreIsUnreachable() {
    // 走 run(args) 而不是 builder.properties()：后者是 defaultProperties，优先级低于 application.yml，
    // 会被 knowledge.qdrant.host 等 YAML 值盖掉；命令行 args 是最高的 commandLineArgs 源。
    String[] args = {
      "--spring.flyway.enabled=false",
      // 离线友好覆盖，与 ApplicationContextSmokeTest 保持同一组开关
      "--crm.ai.knowledge-retrieval.mock-enabled=false",
      "--spring.ai.dashscope.api-key=sk-fail-fast-placeholder",
      // 被验证项：provider 声明用 Qdrant，而端点指向必然拒绝连接的端口
      "--rag.vector-store.provider=qdrant",
      "--knowledge.qdrant.host=127.0.0.1",
      "--knowledge.qdrant.port=1",
      "--knowledge.qdrant.initialize-on-startup=false",
      // MinIO 走内存回退，确保失败唯一归因到 Qdrant
      "--knowledge.storage.provider=in-memory",
      "--server.port=0"
    };

    long start = System.nanoTime();
    Throwable failure =
        catchThrowable(
            () -> {
              ConfigurableApplicationContext context =
                  new SpringApplicationBuilder(CrmApplication.class)
                      .web(WebApplicationType.SERVLET)
                      .bannerMode(Banner.Mode.OFF)
                      .profiles("test")
                      .build()
                      .run(args);
              context.close();
            });
    long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

    assertThat(failure).as("Qdrant 不可达时启动必须失败").isNotNull();
    assertThat(messagesOf(failure))
        .anyMatch(message -> message.contains("Qdrant 向量库不可达"))
        .anyMatch(message -> message.contains("failFastValidator"));
    // 挂死（未截断探测）与快速失败的分界：整轮 refresh 含 JVM/Spring 装配也不该越过 60s
    assertThat(elapsedMs).as("整轮启动耗时 %sms（阈值 60000ms）", elapsedMs).isLessThan(60_000L);
  }

  private List<String> messagesOf(Throwable throwable) {
    List<String> messages = new ArrayList<>();
    for (Throwable current = throwable; current != null; current = current.getCause()) {
      messages.add(String.valueOf(current) + " | " + current.getClass().getName());
      if (current.getCause() == current) {
        break;
      }
    }
    return messages;
  }
}
