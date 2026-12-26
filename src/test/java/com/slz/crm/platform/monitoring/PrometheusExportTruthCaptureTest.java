package com.slz.crm.platform.monitoring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.slz.crm.CrmApplication;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.SortedSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Prometheus 真实指标名采集测试：启动完整上下文从 {@code /actuator/prometheus} 采集实际导出名与 label 至 {@code
 * target/prometheus-export/}，供 {@code deploy/prometheus/expected-metric-names.txt} 对齐。
 *
 * <p>需保留 {@link AutoConfigureObservability}（防止 Boot 测试上下文禁用 metrics 导出）与 {@code
 * platform.actuator.protected-enabled=false}（避免无 JWT 被拦截）。
 */
@SpringBootTest(
    classes = CrmApplication.class,
    properties = {
      "rag.vector-store.provider=in-memory",
      "knowledge.storage.provider=in-memory",
      "crm.ai.knowledge-retrieval.mock-enabled=false",
      "spring.ai.dashscope.api-key=sk-prometheus-truth-capture-placeholder",
      "spring.flyway.enabled=false",
      // 采集要拿到裸导出，不能被 actuator 鉴权过滤器拦成 401（生产恒开，仅本测试覆盖）
      "platform.actuator.protected-enabled=false"
    })
@AutoConfigureObservability
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PrometheusExportTruthCaptureTest {

  private static final Path OUTPUT_DIR = Path.of("target", "prometheus-export").toAbsolutePath();

  @Autowired private MockMvc mockMvc;
  @Autowired private MeterRegistry meterRegistry;
  @Autowired private ApplicationContext applicationContext;
  @Autowired private com.slz.crm.common.properties.ActuatorProtectionProperties actuatorProperties;

  @Test
  void captureActualPrometheusExport() throws Exception {
    assertThat(meterRegistry)
        .as(
            "Boot 3.5 + micrometer-registry-prometheus 必须装配 PrometheusMeterRegistry，实际 MeterRegistry beans="
                + java.util.Arrays.toString(
                    applicationContext.getBeanNamesForType(MeterRegistry.class)))
        .isInstanceOf(PrometheusMeterRegistry.class);

    String registryBody = ((PrometheusMeterRegistry) meterRegistry).scrape();
    String endpointBody =
        mockMvc
            .perform(get("/actuator/prometheus"))
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);

    Map<String, SortedSet<String>> endpointMeters =
        PrometheusExposition.parseExposition(endpointBody);
    Map<String, SortedSet<String>> registryMeters =
        PrometheusExposition.parseExposition(registryBody);

    // 端点导出 = 注册表 scrape ∪ 服务这次 scrape 自身产生的请求指标；反向包含不成立，故只断言单向。
    assertThat(endpointMeters.keySet())
        .as("端点名集合必须覆盖注册表名集合，否则采集口径不可信")
        .containsAll(registryMeters.keySet());
    assertThat(endpointMeters.keySet())
        .as("线程池拒绝计数必须以 _total 后缀导出（消费端资产的名字以此为准）")
        .anyMatch(name -> name.startsWith("async_") && name.endsWith("_total"));
    assertThat(endpointMeters.keySet())
        .as("ExecutorServiceMetrics 绑定的 executor_* 族必须在导出里（ApplicationRunner 必须已执行）")
        .anyMatch(name -> name.startsWith("executor_"));
    assertThat(endpointMeters.keySet()).hasSizeGreaterThan(50);

    writeArtifacts(endpointBody, endpointMeters);
  }

  /**
   * 抓取侧鉴权事实核验（复用上面同一个缓存上下文，不再启一次）。
   *
   * <p>把 actuator 保护开关临时打开，匿名 {@code GET /actuator/prometheus} 必须被拒。这条断言就是 {@code
   * deploy/prometheus/prometheus.yml} 里"crm-app 这个 target 会停在 DOWN"那句注释的证据， 也是 TASK-16
   * 交接时唯一没被闭合的环节：指标端点该怎么暴露给监控系统是安全口径决策，不在本任务边界里擅自放开。
   */
  @Test
  void anonymousScrapeIsRejectedWhileProtectionIsOn() throws Exception {
    boolean before = actuatorProperties.isProtectedEnabled();
    actuatorProperties.setProtectedEnabled(true);
    try {
      int status =
          mockMvc.perform(get("/actuator/prometheus")).andReturn().getResponse().getStatus();
      assertThat(status)
          .as("保护开启时，无 JWT 的 Prometheus 抓取应被 ActuatorProtectionFilter 拒掉")
          .isEqualTo(401);
    } finally {
      actuatorProperties.setProtectedEnabled(before);
    }
  }

  private void writeArtifacts(String body, Map<String, SortedSet<String>> meters)
      throws IOException {
    Files.createDirectories(OUTPUT_DIR);
    Files.writeString(
        OUTPUT_DIR.resolve("actuator-prometheus-raw.txt"), body, StandardCharsets.UTF_8);

    StringBuilder names = new StringBuilder();
    for (Map.Entry<String, SortedSet<String>> entry : meters.entrySet()) {
      names.append(entry.getKey());
      if (!entry.getValue().isEmpty()) {
        names.append(" [").append(String.join(",", entry.getValue())).append(']');
      }
      names.append('\n');
    }
    Files.writeString(
        OUTPUT_DIR.resolve("expected-metric-names.txt"), names, StandardCharsets.UTF_8);

    StringBuilder threadPool = new StringBuilder();
    for (String line : body.split("\n")) {
      String head = line.startsWith("#") ? line.substring(1).strip().replace("TYPE ", "") : line;
      if (head.startsWith("async_") || head.startsWith("executor_")) {
        threadPool.append(line).append('\n');
      }
    }
    Files.writeString(
        OUTPUT_DIR.resolve("thread-pool-lines.txt"), threadPool, StandardCharsets.UTF_8);
    System.out.println("[truth-capture] exported metric families = " + meters.size());
    System.out.println("[truth-capture] output dir = " + OUTPUT_DIR);
    System.out.print("[truth-capture] thread-pool exposition:\n" + threadPool);
  }
}
