package com.slz.crm.platform.token;

import com.slz.crm.platform.contract.TokenUsageRecord;
import com.slz.crm.platform.contract.TokenUsageRecorder;
import com.slz.crm.platform.contract.TokenUsageType;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** Token 预算在途预留与幂等可重试结算账本（单副本进程内并发原子性实现）。 */
final class TokenBudgetReservationLedger {

  private final Clock clock;
  private final long reservationTtlSeconds;
  private final ConcurrentHashMap<String, Object> scopeLocks = new ConcurrentHashMap<>();
  private final ConcurrentHashMap<String, ReservationEntry> reservations =
      new ConcurrentHashMap<>();

  TokenBudgetReservationLedger(Clock clock, long reservationTtlSeconds) {
    this.clock = clock;
    this.reservationTtlSeconds = Math.max(1L, reservationTtlSeconds);
  }

  Object lockForScope(String scopeKey) {
    return scopeLocks.computeIfAbsent(scopeKey, ignored -> new Object());
  }

  TokenBudgetDecision reserveLocked(
      String reservationId,
      TokenBudgetRequest request,
      String scopeKey,
      TokenBudgetProperties properties,
      Supplier<TokenBudgetDecision> evaluator) {
    TokenBudgetDecision result;
    ReservationEntry existing = reservations.get(reservationId);
    if (existing != null && existing.status == ReservationStatus.RESERVED) {
      result =
          TokenBudgetDecision.allow(
              properties.getDailyLimit(),
              0,
              existing.reservedTokens,
              Math.max(0, properties.getDailyLimit() - existing.reservedTokens));
    } else {
      LocalDateTime now = LocalDateTime.now(clock);
      reclaimExpiredLocked(scopeKey, now);
      result = evaluator.get();
      if (result.allowed()) {
        reservations.put(
            reservationId,
            new ReservationEntry(
                scopeKey,
                request.usageType(),
                now.toLocalDate(),
                YearMonth.from(now),
                request.estimatedTokens(),
                now.plusSeconds(reservationTtlSeconds)));
      }
    }
    return result;
  }

  boolean settle(String reservationId, TokenUsageRecord usageRecord, TokenUsageRecorder recorder) {
    boolean settled;
    if (reservationId == null || reservationId.isBlank()) {
      recordFallbackUsage(usageRecord, recorder);
      settled = true;
    } else {
      ReservationEntry entry = findOrCreateAdHoc(reservationId, usageRecord);
      synchronized (lockForScope(entry.scopeKey)) {
        TokenUsageRecord effectiveRecord = usageRecord != null ? usageRecord : entry.pendingRecord;
        if (entry.usagePersisted) {
          if (entry.isInFlight()) {
            entry.status = ReservationStatus.SETTLED;
          }
          settled = true;
        } else if (effectiveRecord == null) {
          if (entry.isInFlight()) {
            entry.status = ReservationStatus.RELEASED;
          }
          settled = true;
        } else if (persistUsageSafely(effectiveRecord, recorder)) {
          entry.usagePersisted = true;
          entry.pendingRecord = null;
          entry.status = ReservationStatus.SETTLED;
          settled = true;
        } else {
          entry.pendingRecord = effectiveRecord;
          if (entry.status != ReservationStatus.RELEASED) {
            entry.status = ReservationStatus.SETTLEMENT_PENDING;
          }
          settled = false;
        }
      }
    }
    return settled;
  }

  void release(String reservationId) {
    if (reservationId == null || reservationId.isBlank()) {
      return;
    }
    ReservationEntry entry = reservations.get(reservationId);
    if (entry != null) {
      synchronized (lockForScope(entry.scopeKey)) {
        if (entry.isInFlight()) {
          entry.status = ReservationStatus.RELEASED;
        }
      }
    }
  }

  long inFlightTokens(String scopeKey) {
    long sum = 0L;
    synchronized (lockForScope(scopeKey)) {
      LocalDateTime now = LocalDateTime.now(clock);
      reclaimExpiredLocked(scopeKey, now);
      LocalDate today = now.toLocalDate();
      for (ReservationEntry entry : reservations.values()) {
        if (scopeKey.equals(entry.scopeKey) && entry.isInFlight() && today.equals(entry.dayKey)) {
          sum += entry.reservedTokens;
        }
      }
    }
    return sum;
  }

  void reclaimExpiredLocked(String scopeKey, LocalDateTime now) {
    for (ReservationEntry entry : reservations.values()) {
      if (scopeKey.equals(entry.scopeKey)
          && entry.isInFlight()
          && entry.expireAt != null
          && entry.expireAt.isBefore(now)) {
        entry.status = ReservationStatus.RELEASED;
      }
    }
  }

  long sumInFlightForDayLocked(String scopeKey, LocalDate day, TokenUsageType requestedType) {
    long total = 0L;
    for (ReservationEntry entry : reservations.values()) {
      if (scopeKey.equals(entry.scopeKey)
          && entry.isInFlight()
          && day.equals(entry.dayKey)
          && matchesUsageType(requestedType, entry.usageType)) {
        total += entry.reservedTokens;
      }
    }
    return total;
  }

  long sumInFlightForMonthLocked(String scopeKey, YearMonth month, TokenUsageType requestedType) {
    long total = 0L;
    for (ReservationEntry entry : reservations.values()) {
      if (scopeKey.equals(entry.scopeKey)
          && entry.isInFlight()
          && month.equals(entry.monthKey)
          && matchesUsageType(requestedType, entry.usageType)) {
        total += entry.reservedTokens;
      }
    }
    return total;
  }

  private ReservationEntry findOrCreateAdHoc(String reservationId, TokenUsageRecord usageRecord) {
    ReservationEntry existing = reservations.get(reservationId);
    ReservationEntry result;
    if (existing != null) {
      result = existing;
    } else {
      ReservationEntry adHoc =
          new ReservationEntry(
              usageRecord == null ? "GLOBAL:GLOBAL" : "USER:" + usageRecord.userIdRef(),
              usageRecord == null ? null : usageRecord.type(),
              LocalDate.now(clock),
              YearMonth.now(clock),
              0L,
              LocalDateTime.now(clock).plusSeconds(reservationTtlSeconds));
      ReservationEntry raced = reservations.putIfAbsent(reservationId, adHoc);
      result = raced != null ? raced : adHoc;
    }
    return result;
  }

  private boolean matchesUsageType(TokenUsageType requested, TokenUsageType reserved) {
    return requested == null || reserved == null || requested == reserved;
  }

  @SuppressWarnings("PMD.AvoidCatchingGenericException") // 兼容非TokenUsageRecorderImpl实现：记录异常转待重试状态
  private boolean persistUsageSafely(TokenUsageRecord usageRecord, TokenUsageRecorder recorder) {
    boolean ok = true;
    if (usageRecord != null && recorder != null) {
      if (recorder instanceof TokenUsageRecorderImpl impl) {
        ok = impl.tryRecord(usageRecord);
      } else {
        try {
          recorder.record(usageRecord);
        } catch (RuntimeException ignored) {
          ok = false;
        }
      }
    }
    return ok;
  }

  private void recordFallbackUsage(TokenUsageRecord usageRecord, TokenUsageRecorder recorder) {
    if (usageRecord != null && recorder != null) {
      recorder.record(usageRecord);
    }
  }

  private enum ReservationStatus {
    RESERVED,
    SETTLEMENT_PENDING,
    SETTLED,
    RELEASED
  }

  private static final class ReservationEntry {
    private final String scopeKey;
    private final TokenUsageType usageType;
    private final LocalDate dayKey;
    private final YearMonth monthKey;
    private final long reservedTokens;
    private final LocalDateTime expireAt;
    private ReservationStatus status = ReservationStatus.RESERVED;
    private boolean usagePersisted;
    private TokenUsageRecord pendingRecord;

    private ReservationEntry(
        String scopeKey,
        TokenUsageType usageType,
        LocalDate dayKey,
        YearMonth monthKey,
        long reservedTokens,
        LocalDateTime expireAt) {
      this.scopeKey = scopeKey;
      this.usageType = usageType;
      this.dayKey = dayKey;
      this.monthKey = monthKey;
      this.reservedTokens = reservedTokens;
      this.expireAt = expireAt;
    }

    private boolean isInFlight() {
      return status == ReservationStatus.RESERVED || status == ReservationStatus.SETTLEMENT_PENDING;
    }
  }
}
