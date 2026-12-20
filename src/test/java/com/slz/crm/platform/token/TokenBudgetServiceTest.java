package com.slz.crm.platform.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;

import com.slz.crm.platform.contract.TokenUsageType;
import com.slz.crm.platform.mapper.PlatformTokenUsageMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** Token 请求前预算边界测试。 */
@ExtendWith(MockitoExtension.class)
class TokenBudgetServiceTest {

  @Mock private PlatformTokenUsageMapper mapper;

  private TokenBudgetProperties properties;
  private SimpleMeterRegistry registry;

  private TokenBudgetService service;

  @BeforeEach
  void setUp() {
    properties = new TokenBudgetProperties();
    properties.setDailyLimit(100);
    properties.setMonthlyLimit(1000);
    registry = new SimpleMeterRegistry();
    service = new TokenBudgetService(mapper, properties, registry);
  }

  @Test
  void shouldRejectDailyBudgetBoundary() {
    // 接线后默认灰度关闭（TokenBudgetProperties 默认 false），闸行为测试显式开启
    properties.setEnabled(true);
    TokenBudgetRequest request =
        new TokenBudgetRequest(TokenBudgetScope.USER, "user:1", TokenUsageType.CHAT, 20);
    when(mapper.sumTokensForBudget(
            any(),
            any(),
            eq("user:1"),
            isNull(),
            isNull(),
            eq(List.of(TokenUsageType.CHAT.name(), TokenUsageType.CHAT.wireName()))))
        .thenReturn(90L);

    TokenBudgetDecision decision = service.check(request);

    assertThat(decision.allowed()).isFalse();
    assertThat(decision.limit()).isEqualTo(100);
    assertThat(decision.used()).isEqualTo(90);
    assertThat(decision.remaining()).isZero();
    assertThat(decision.retryAfterSeconds()).isPositive();
    assertThat(registry.get("platform.token.budget.rejected").counter().count()).isEqualTo(1.0);
  }

  @Test
  void shouldAllowWithinDailyAndMonthlyBudget() {
    properties.setEnabled(true);
    TokenBudgetRequest request =
        new TokenBudgetRequest(TokenBudgetScope.USER, "user:1", TokenUsageType.CHAT, 20);
    when(mapper.sumTokensForBudget(
            any(),
            any(),
            eq("user:1"),
            isNull(),
            isNull(),
            eq(List.of(TokenUsageType.CHAT.name(), TokenUsageType.CHAT.wireName()))))
        .thenReturn(50L);

    TokenBudgetDecision decision = service.check(request);

    assertThat(decision.allowed()).isTrue();
    assertThat(decision.remaining()).isEqualTo(30);
  }

  @Test
  void shouldAllowEstimateThatExactlyFitsDailyBalance() {
    properties.setEnabled(true);
    when(mapper.sumTokensForBudget(any(), any(), eq("user:1"), isNull(), isNull(), any()))
        .thenReturn(70L, 300L);

    TokenBudgetDecision decision =
        service.check(
            new TokenBudgetRequest(TokenBudgetScope.USER, "user:1", TokenUsageType.CHAT, 30));

    assertThat(decision.allowed()).isTrue();
    assertThat(decision.limit()).isEqualTo(100);
    assertThat(decision.used()).isEqualTo(70);
    assertThat(decision.remaining()).isZero();
  }

  @Test
  void shouldReportBalanceFromMonthlyPeriodWhenItIsTighter() {
    properties.setEnabled(true);
    when(mapper.sumTokensForBudget(any(), any(), eq("user:1"), isNull(), isNull(), any()))
        .thenReturn(10L, 970L);

    TokenBudgetDecision decision =
        service.check(
            new TokenBudgetRequest(TokenBudgetScope.USER, "user:1", TokenUsageType.CHAT, 20));

    assertThat(decision.allowed()).isTrue();
    assertThat(decision.limit()).isEqualTo(1000);
    assertThat(decision.used()).isEqualTo(970);
    assertThat(decision.remaining()).isEqualTo(10);
  }

  @Test
  void shouldRejectEstimateOneTokenAboveMonthlyBalance() {
    properties.setEnabled(true);
    when(mapper.sumTokensForBudget(any(), any(), eq("user:1"), isNull(), isNull(), any()))
        .thenReturn(10L, 970L);

    TokenBudgetDecision decision =
        service.check(
            new TokenBudgetRequest(TokenBudgetScope.USER, "user:1", TokenUsageType.CHAT, 31));

    assertThat(decision.allowed()).isFalse();
    assertThat(decision.limit()).isEqualTo(1000);
    assertThat(decision.used()).isEqualTo(970);
    assertThat(decision.remaining()).isZero();
  }

  @Test
  void shouldRejectZeroEstimateOnceLedgerReachesLimit() {
    properties.setEnabled(true);
    when(mapper.sumTokensForBudget(any(), any(), eq("user:1"), isNull(), isNull(), any()))
        .thenReturn(100L);

    TokenBudgetDecision decision =
        service.check(
            new TokenBudgetRequest(TokenBudgetScope.USER, "user:1", TokenUsageType.CHAT, 0));

    assertThat(decision.allowed()).isFalse();
    assertThat(decision.used()).isEqualTo(100);
    assertThat(decision.remaining()).isZero();
  }

  @Test
  void shouldBypassWhenDisabled() {
    properties.setEnabled(false);
    TokenBudgetRequest request =
        new TokenBudgetRequest(TokenBudgetScope.GLOBAL, "GLOBAL", TokenUsageType.EMBEDDING, 100000);

    TokenBudgetDecision decision = service.check(request);

    assertThat(decision.allowed()).isTrue();
  }

  @Test
  void shouldRejectNullScopeIdForUserAndSession() {
    properties.setEnabled(true);
    TokenBudgetRequest userReq =
        new TokenBudgetRequest(TokenBudgetScope.USER, null, TokenUsageType.CHAT, 10);
    TokenBudgetRequest sessionReq =
        new TokenBudgetRequest(TokenBudgetScope.SESSION, " ", TokenUsageType.CHAT, 10);

    org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.check(userReq))
        .isInstanceOf(IllegalArgumentException.class);
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.check(sessionReq))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
