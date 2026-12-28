package com.slz.crm.platform.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.slz.crm.platform.contract.TokenUsageRecord;
import com.slz.crm.platform.contract.TokenUsageType;
import com.slz.crm.platform.mapper.PlatformTokenUsageMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

/** Token 预算原子准入、并发额度争抢、可重试结算、重复结算去重、取消释放与缺失用量测试。 */
@DisplayName("Token 并发预留与可重试原子结算")
class TokenBudgetConcurrencyAndSettlementTest {

  private static final Clock FIXED_CLOCK =
      Clock.fixed(Instant.parse("2026-12-27T04:00:00Z"), ZoneId.of("Asia/Shanghai"));

  @Test
  @DisplayName("默认开关保持关闭；启用后并发争抢在途额度严格不超过日/月上限")
  void concurrentReserve_neverExceedsDailyOrMonthlyLimits_andDefaultIsDisabled() throws Exception {
    TokenBudgetProperties props = new TokenBudgetProperties();
    assertThat(props.isEnabled()).isFalse();

    props.setEnabled(true);
    props.setDailyLimit(1000L);
    props.setMonthlyLimit(1500L);

    PlatformTokenUsageMapper mapper = mock(PlatformTokenUsageMapper.class);
    AtomicLong persistedUsed = new AtomicLong(400L);
    when(mapper.sumTokensForBudget(any(), any(), any(), any(), any(), any()))
        .thenAnswer(inv -> persistedUsed.get());

    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    TokenBudgetService service = new TokenBudgetService(mapper, props, registry, FIXED_CLOCK);

    // 剩余日额度 = 1000 - 400 = 600；8 个并发请求各预估 200 → 至多 3 个获准（3 * 200 = 600）
    int threads = 8;
    ExecutorService pool = Executors.newFixedThreadPool(threads);
    CountDownLatch ready = new CountDownLatch(threads);
    CountDownLatch go = new CountDownLatch(1);
    List<Callable<TokenBudgetDecision>> tasks = new ArrayList<>();
    for (int i = 0; i < threads; i++) {
      final int idx = i;
      tasks.add(
          () -> {
            ready.countDown();
            go.await();
            return service.reserve(
                "gen-conc-" + idx,
                new TokenBudgetRequest(TokenBudgetScope.USER, "user:42", TokenUsageType.CHAT, 200));
          });
    }
    List<Future<TokenBudgetDecision>> futures = new ArrayList<>();
    for (Callable<TokenBudgetDecision> task : tasks) {
      futures.add(pool.submit(task));
    }
    ready.await();
    go.countDown();

    int allowed = 0;
    int rejected = 0;
    for (Future<TokenBudgetDecision> future : futures) {
      TokenBudgetDecision d = future.get();
      if (d.allowed()) {
        allowed++;
      } else {
        rejected++;
        assertThat(d.reason()).isEqualTo("TOKEN_BUDGET_EXCEEDED");
      }
    }
    pool.shutdown();

    assertThat(allowed).isEqualTo(3);
    assertThat(rejected).isEqualTo(5);
    assertThat(service.inFlightTokens(TokenBudgetScope.USER, "user:42")).isEqualTo(600L);

    // 校验月度收紧上限同样拦截（已用 400 + 在途 600 = 1000，若日限调大至 5000 仍受月限 1500 约束）
    props.setDailyLimit(5000L);
    TokenBudgetDecision monthlyAllow =
        service.reserve(
            "gen-month-1",
            new TokenBudgetRequest(TokenBudgetScope.USER, "user:42", TokenUsageType.CHAT, 500));
    TokenBudgetDecision monthlyReject =
        service.reserve(
            "gen-month-2",
            new TokenBudgetRequest(TokenBudgetScope.USER, "user:42", TokenUsageType.CHAT, 1));
    assertThat(monthlyAllow.allowed()).isTrue();
    assertThat(monthlyReject.allowed()).isFalse();
  }

  @Test
  @DisplayName("可重试结算与重复结算去重：瞬时落库失败保持待重试，成功后重复结算幂等不双记")
  @SuppressWarnings("unchecked")
  void settle_retriesOnTransientFailure_andDeduplicatesRepeatedSettlement() {
    TokenBudgetProperties props = new TokenBudgetProperties();
    props.setEnabled(true);
    props.setDailyLimit(1000L);
    props.setMonthlyLimit(10000L);

    PlatformTokenUsageMapper budgetMapper = mock(PlatformTokenUsageMapper.class);
    when(budgetMapper.sumTokensForBudget(any(), any(), any(), any(), any(), any())).thenReturn(0L);

    PlatformTokenUsageMapper usageMapper = mock(PlatformTokenUsageMapper.class);
    AtomicInteger dbCalls = new AtomicInteger(0);
    when(usageMapper.insert(any(PlatformTokenUsageEntity.class)))
        .thenAnswer(
            inv -> {
              if (dbCalls.incrementAndGet() == 1) {
                throw new IllegalStateException("瞬时数据库抖动");
              }
              return 1;
            });
    ObjectProvider<PlatformTokenUsageMapper> mapperProvider = mock(ObjectProvider.class);
    when(mapperProvider.getIfAvailable()).thenReturn(usageMapper);

    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    TokenUsageRecorderImpl recorder = new TokenUsageRecorderImpl(mapperProvider, registry);
    TokenBudgetService service = new TokenBudgetService(budgetMapper, props, registry, FIXED_CLOCK);

    assertThat(
            service
                .reserve(
                    "gen-retry-1",
                    new TokenBudgetRequest(
                        TokenBudgetScope.USER, "user:7", TokenUsageType.CHAT, 500))
                .allowed())
        .isTrue();
    assertThat(service.inFlightTokens(TokenBudgetScope.USER, "user:7")).isEqualTo(500L);

    TokenUsageRecord record =
        new TokenUsageRecord(
            "qwen-plus", "user:7", "11", null, TokenUsageType.CHAT, 80L, 40L, 120L, true);

    // 第 1 次结算落库失败 → 返回 false，仍占位在途防止超用
    assertThat(service.settle("gen-retry-1", record, recorder)).isFalse();
    assertThat(service.inFlightTokens(TokenBudgetScope.USER, "user:7")).isEqualTo(500L);

    // 第 2 次重试结算成功 → 返回 true，在途预留释放，DB 仅成功插入 1 条
    assertThat(service.settle("gen-retry-1", record, recorder)).isTrue();
    assertThat(service.inFlightTokens(TokenBudgetScope.USER, "user:7")).isZero();
    verify(usageMapper, times(2)).insert(any(PlatformTokenUsageEntity.class));

    // 第 3 次重复结算 → 幂等直接返回 true，绝不再调用 insert
    assertThat(service.settle("gen-retry-1", record, recorder)).isTrue();
    verify(usageMapper, times(2)).insert(any(PlatformTokenUsageEntity.class));
  }

  @Test
  @DisplayName("取消释放、缺失用量结算与过期预留自动回收")
  @SuppressWarnings("unchecked")
  void releaseOnCancel_missingUsageSettlement_andExpiredReservationReclamation() {
    TokenBudgetProperties props = new TokenBudgetProperties();
    props.setEnabled(true);
    props.setDailyLimit(1000L);
    props.setMonthlyLimit(10000L);

    PlatformTokenUsageMapper budgetMapper = mock(PlatformTokenUsageMapper.class);
    when(budgetMapper.sumTokensForBudget(any(), any(), any(), any(), any(), any())).thenReturn(0L);
    PlatformTokenUsageMapper usageMapper = mock(PlatformTokenUsageMapper.class);
    when(usageMapper.insert(any(PlatformTokenUsageEntity.class))).thenReturn(1);
    ObjectProvider<PlatformTokenUsageMapper> mapperProvider = mock(ObjectProvider.class);
    when(mapperProvider.getIfAvailable()).thenReturn(usageMapper);

    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    TokenUsageRecorderImpl recorder = new TokenUsageRecorderImpl(mapperProvider, registry);

    // 使用可变时钟验证超时预留回收
    AtomicLong epochMillis = new AtomicLong(Instant.parse("2026-12-27T04:00:00Z").toEpochMilli());
    Clock mutableClock =
        new Clock() {
          @Override
          public ZoneId getZone() {
            return ZoneId.of("Asia/Shanghai");
          }

          @Override
          public Clock withZone(ZoneId zone) {
            return this;
          }

          @Override
          public Instant instant() {
            return Instant.ofEpochMilli(epochMillis.get());
          }
        };

    TokenBudgetService service =
        new TokenBudgetService(budgetMapper, props, registry, mutableClock, 10L);

    // 1. 取消释放：预留 600 后释放，立即可再次预留 600
    assertThat(
            service
                .reserve(
                    "gen-cancel",
                    new TokenBudgetRequest(
                        TokenBudgetScope.USER, "user:9", TokenUsageType.CHAT, 600))
                .allowed())
        .isTrue();
    service.release("gen-cancel");
    assertThat(service.inFlightTokens(TokenBudgetScope.USER, "user:9")).isZero();

    // 2. 缺失 usage 结算：诚实上报 null usage（记录 ai.token.usage.unavailable）并释放预留
    assertThat(
            service
                .reserve(
                    "gen-missing-usage",
                    new TokenBudgetRequest(
                        TokenBudgetScope.USER, "user:9", TokenUsageType.CHAT, 600))
                .allowed())
        .isTrue();
    TokenUsageRecord missingUsage =
        new TokenUsageRecord(
            "qwen-plus", "user:9", "12", null, TokenUsageType.CHAT, null, null, null, true);
    assertThat(service.settle("gen-missing-usage", missingUsage, recorder)).isTrue();
    assertThat(service.inFlightTokens(TokenBudgetScope.USER, "user:9")).isZero();
    assertThat(registry.get("ai.token.usage.unavailable").counter().count()).isEqualTo(1.0);

    // 3. 崩溃/滞留预留超时自动回收：占满 1000 后推进时钟 11 秒 → 滞留额度被自动回收
    assertThat(
            service
                .reserve(
                    "gen-leak",
                    new TokenBudgetRequest(
                        TokenBudgetScope.USER, "user:9", TokenUsageType.CHAT, 1000))
                .allowed())
        .isTrue();
    assertThat(
            service
                .reserve(
                    "gen-blocked",
                    new TokenBudgetRequest(TokenBudgetScope.USER, "user:9", TokenUsageType.CHAT, 1))
                .allowed())
        .isFalse();
    epochMillis.addAndGet(11_000L);
    assertThat(
            service
                .reserve(
                    "gen-after-reclaim",
                    new TokenBudgetRequest(
                        TokenBudgetScope.USER, "user:9", TokenUsageType.CHAT, 1000))
                .allowed())
        .isTrue();

    // 4. 预留先超时回收、真实用量后到：即使首次结算失败也可重试，最终真实用量必须按 generationId 入账一次，且不重复入账
    AtomicInteger lateDbCalls = new AtomicInteger(0);
    PlatformTokenUsageMapper lateUsageMapper = mock(PlatformTokenUsageMapper.class);
    when(lateUsageMapper.insert(any(PlatformTokenUsageEntity.class)))
        .thenAnswer(
            inv -> {
              if (lateDbCalls.incrementAndGet() == 1) {
                throw new IllegalStateException("瞬时失败");
              }
              return 1;
            });
    ObjectProvider<PlatformTokenUsageMapper> lateProvider = mock(ObjectProvider.class);
    when(lateProvider.getIfAvailable()).thenReturn(lateUsageMapper);
    TokenUsageRecorderImpl lateRecorder = new TokenUsageRecorderImpl(lateProvider, registry);

    assertThat(
            service
                .reserve(
                    "gen-reclaim-late",
                    new TokenBudgetRequest(
                        TokenBudgetScope.USER, "user:10", TokenUsageType.CHAT, 500))
                .allowed())
        .isTrue();
    epochMillis.addAndGet(11_000L);
    // 触发过期回收，在途归零
    assertThat(service.inFlightTokens(TokenBudgetScope.USER, "user:10")).isZero();

    TokenUsageRecord lateRealUsage =
        new TokenUsageRecord(
            "qwen-plus", "user:10", "13", null, TokenUsageType.CHAT, 60L, 40L, 100L, true);
    // 首次晚到结算失败，不重新占在途额度，且保留可重试能力
    assertThat(service.settle("gen-reclaim-late", lateRealUsage, lateRecorder)).isFalse();
    assertThat(service.inFlightTokens(TokenBudgetScope.USER, "user:10")).isZero();
    // 重试晚到结算成功并仅成功入账一次；再次调用幂等跳过
    assertThat(service.settle("gen-reclaim-late", lateRealUsage, lateRecorder)).isTrue();
    assertThat(service.settle("gen-reclaim-late", lateRealUsage, lateRecorder)).isTrue();
    verify(lateUsageMapper, times(2)).insert(any(PlatformTokenUsageEntity.class));
  }
}
