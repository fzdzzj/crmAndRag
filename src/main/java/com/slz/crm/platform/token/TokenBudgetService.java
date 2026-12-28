package com.slz.crm.platform.token;

import com.slz.crm.platform.contract.TokenUsageRecord;
import com.slz.crm.platform.contract.TokenUsageRecorder;
import com.slz.crm.platform.mapper.PlatformTokenUsageMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 请求前 Token 预算检查与原子在途预留/结算服务。
 *
 * <p>启用预算（{@code platform.token-budget.enabled=true}）时：在途账本与幂等控制委托给 {@link
 * TokenBudgetReservationLedger}，按作用域锁串行核算日/月已落账与在途预留额度；跨进程持久需待 {@code V44} 迁移获批。
 */
@Service
public class TokenBudgetService {

  private static final long DEFAULT_RESERVATION_TTL_SECONDS = 600L;

  private final PlatformTokenUsageMapper tokenUsageMapper;
  private final TokenBudgetProperties properties;
  private final MeterRegistry meterRegistry;
  private final Clock clock;
  private final TokenBudgetReservationLedger ledger;

  @Autowired
  public TokenBudgetService(
      PlatformTokenUsageMapper tokenUsageMapper,
      TokenBudgetProperties properties,
      MeterRegistry meterRegistry) {
    this(
        tokenUsageMapper,
        properties,
        meterRegistry,
        Clock.systemDefaultZone(),
        DEFAULT_RESERVATION_TTL_SECONDS);
  }

  TokenBudgetService(
      PlatformTokenUsageMapper tokenUsageMapper,
      TokenBudgetProperties properties,
      MeterRegistry meterRegistry,
      Clock clock) {
    this(tokenUsageMapper, properties, meterRegistry, clock, DEFAULT_RESERVATION_TTL_SECONDS);
  }

  TokenBudgetService(
      PlatformTokenUsageMapper tokenUsageMapper,
      TokenBudgetProperties properties,
      MeterRegistry meterRegistry,
      Clock clock,
      long reservationTtlSeconds) {
    this.tokenUsageMapper = tokenUsageMapper;
    this.properties = properties;
    this.meterRegistry = meterRegistry;
    this.clock = clock;
    this.ledger = new TokenBudgetReservationLedger(clock, reservationTtlSeconds);
  }

  /** 检查当前预算（含日/月已落账与在途预留；只读检查，不占在途额度）。 */
  public TokenBudgetDecision check(TokenBudgetRequest request) {
    validateRequest(request);
    TokenBudgetDecision result;
    if (!properties.isEnabled()) {
      result =
          TokenBudgetDecision.allow(Long.MAX_VALUE, 0, request.estimatedTokens(), Long.MAX_VALUE);
    } else {
      String scopeKey = scopeKey(request.scope(), request.scopeId());
      synchronized (ledger.lockForScope(scopeKey)) {
        result = evaluateDailyAndMonthly(request, scopeKey);
      }
    }
    return result;
  }

  /** 原子校验并预留日/月在途额度。同一 {@code reservationId} 重复调用幂等返回允许。 */
  public TokenBudgetDecision reserve(String reservationId, TokenBudgetRequest request) {
    validateRequest(request);
    if (reservationId == null || reservationId.isBlank()) {
      throw new IllegalArgumentException("reservationId 不能为空");
    }
    TokenBudgetDecision result;
    if (!properties.isEnabled()) {
      result =
          TokenBudgetDecision.allow(Long.MAX_VALUE, 0, request.estimatedTokens(), Long.MAX_VALUE);
    } else {
      String scopeKey = scopeKey(request.scope(), request.scopeId());
      synchronized (ledger.lockForScope(scopeKey)) {
        result =
            ledger.reserveLocked(
                reservationId,
                request,
                scopeKey,
                properties,
                () -> evaluateDailyAndMonthly(request, scopeKey));
      }
    }
    return result;
  }

  /** 结算并释放对应预留额度（幂等且支持瞬时落库失败后的重试）。 */
  public boolean settle(
      String reservationId, TokenUsageRecord usageRecord, TokenUsageRecorder recorder) {
    return ledger.settle(reservationId, usageRecord, recorder);
  }

  /** 释放未消耗或已取消的在途预留额度（幂等）。 */
  public void release(String reservationId) {
    ledger.release(reservationId);
  }

  /** 查询当前作用域下仍在途的预留额度（仅用于观测/测试）。 */
  public long inFlightTokens(TokenBudgetScope scope, String scopeId) {
    return ledger.inFlightTokens(scopeKey(scope, scopeId));
  }

  private TokenBudgetDecision evaluateDailyAndMonthly(TokenBudgetRequest request, String scopeKey) {
    LocalDateTime now = LocalDateTime.now(clock);
    ledger.reclaimExpiredLocked(scopeKey, now);
    LocalDate day = now.toLocalDate();
    YearMonth month = YearMonth.from(now);
    long dailyInFlight = ledger.sumInFlightForDayLocked(scopeKey, day, request.usageType());
    TokenBudgetDecision dailyDecision =
        evaluate(
            request,
            now,
            day.atStartOfDay(),
            day.plusDays(1).atStartOfDay(),
            properties.getDailyLimit(),
            dailyInFlight);
    TokenBudgetDecision result;
    if (!dailyDecision.allowed()) {
      result = dailyDecision;
    } else {
      long monthlyInFlight = ledger.sumInFlightForMonthLocked(scopeKey, month, request.usageType());
      TokenBudgetDecision monthlyDecision =
          evaluate(
              request,
              now,
              month.atDay(1).atStartOfDay(),
              month.plusMonths(1).atDay(1).atStartOfDay(),
              properties.getMonthlyLimit(),
              monthlyInFlight);
      if (!monthlyDecision.allowed()) {
        result = monthlyDecision;
      } else {
        result =
            dailyDecision.remaining() <= monthlyDecision.remaining()
                ? dailyDecision
                : monthlyDecision;
      }
    }
    return result;
  }

  private void validateRequest(TokenBudgetRequest request) {
    Objects.requireNonNull(request, "TokenBudgetRequest 不能为空");
    Objects.requireNonNull(request.scope(), "预算范围不能为空");
    if (request.estimatedTokens() < 0) {
      throw new IllegalArgumentException("预估token不能小于0");
    }
  }

  private String scopeKey(TokenBudgetScope scope, String scopeId) {
    return scope.name() + ":" + (scopeId == null ? "" : scopeId);
  }

  private long usedTokens(TokenBudgetRequest request, LocalDateTime start, LocalDateTime end) {
    String userIdRef = null;
    String sessionId = null;
    Long knowledgeBaseId = null;
    switch (request.scope()) {
      case USER -> userIdRef = requireNonBlank(request.scopeId(), "用户预算 scopeId 不能为空");
      case SESSION -> sessionId = requireNonBlank(request.scopeId(), "会话预算 scopeId 不能为空");
      case KNOWLEDGE_BASE -> knowledgeBaseId = parseKnowledgeBaseId(request.scopeId());
      case GLOBAL -> {
        // 全局预算不加 scope 过滤。
      }
    }
    List<String> usageTypeNames =
        request.usageType() == null
            ? null
            : List.of(request.usageType().name(), request.usageType().wireName());
    return tokenUsageMapper.sumTokensForBudget(
        start, end, userIdRef, sessionId, knowledgeBaseId, usageTypeNames);
  }

  private String requireNonBlank(String value, String message) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(message);
    }
    return value;
  }

  private Long parseKnowledgeBaseId(String scopeId) {
    try {
      return Long.parseLong(scopeId);
    } catch (NumberFormatException exception) {
      throw new IllegalArgumentException("知识库预算 scopeId 必须是数字ID", exception);
    }
  }

  private TokenBudgetDecision evaluate(
      TokenBudgetRequest request,
      LocalDateTime now,
      LocalDateTime start,
      LocalDateTime end,
      long limit,
      long inFlight) {
    long used = usedTokens(request, start, end) + inFlight;
    long available = used >= limit ? 0 : limit - used;
    long remaining = Math.max(0, available - request.estimatedTokens());
    TokenBudgetDecision result;
    if (available == 0 || request.estimatedTokens() > available) {
      long retryAfterSeconds = Math.max(1, Duration.between(now, end).getSeconds());
      meterRegistry
          .counter(
              "platform.token.budget.rejected",
              "scope",
              request.scope().name(),
              "type",
              request.usageType() == null ? "all" : request.usageType().wireName())
          .increment();
      result =
          new TokenBudgetDecision(
              false,
              limit,
              used,
              request.estimatedTokens(),
              remaining,
              retryAfterSeconds,
              "TOKEN_BUDGET_EXCEEDED");
    } else {
      result = TokenBudgetDecision.allow(limit, used, request.estimatedTokens(), remaining);
    }
    return result;
  }
}
