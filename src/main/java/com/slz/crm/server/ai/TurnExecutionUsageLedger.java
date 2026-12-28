package com.slz.crm.server.ai;

import com.slz.crm.platform.resilience.TurnExecutionDeadlineHolder;
import com.slz.crm.pojo.dto.ai.AiDraftResult;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.springframework.ai.chat.metadata.Usage;

/** 单轮生成运行时的用量累加、草稿幂等缓存、工具证据与在途取消句柄账本。 */
final class TurnExecutionUsageLedger {

  private final AtomicLong totalPromptTokens = new AtomicLong(0);
  private final AtomicLong totalCompletionTokens = new AtomicLong(0);
  private final AtomicLong totalTokens = new AtomicLong(0);
  private final AtomicBoolean anyUsageRecorded = new AtomicBoolean(false);

  private final ConcurrentHashMap<String, AiDraftResult> draftIdempotencyCache =
      new ConcurrentHashMap<>();
  private final ConcurrentHashMap<String, Object> draftIdempotencyLocks = new ConcurrentHashMap<>();
  private final List<String> toolEvidenceSnippets = Collections.synchronizedList(new ArrayList<>());
  private final Set<TurnExecutionDeadlineHolder.DeadlineScope> activeScopes =
      ConcurrentHashMap.newKeySet();
  private final Object stepLock = new Object();
  private StepUsageTracker activeStep;

  StepUsageTracker startModelStepUsage() {
    synchronized (stepLock) {
      if (activeStep != null) {
        activeStep.commitTo(this);
      }
      activeStep = new StepUsageTracker(this);
      return activeStep;
    }
  }

  void updateActiveStepUsage(Usage usage) {
    if (!hasAnyUsage(usage)) {
      return;
    }
    synchronized (stepLock) {
      if (activeStep == null) {
        activeStep = new StepUsageTracker(this);
      }
      activeStep.update(usage);
    }
  }

  void commitStepUsage(StepUsageTracker tracker, Usage fallbackUsage) {
    synchronized (stepLock) {
      StepUsageTracker target = tracker != null ? tracker : activeStep;
      if (target != null) {
        if (target.latestSnapshot() == null && hasAnyUsage(fallbackUsage)) {
          target.update(fallbackUsage);
        }
        target.commitTo(this);
      } else if (hasAnyUsage(fallbackUsage)) {
        recordModelStepUsageLocked(fallbackUsage);
      }
    }
  }

  void commitActiveStepUsage() {
    synchronized (stepLock) {
      if (activeStep != null) {
        activeStep.commitTo(this);
      }
    }
  }

  void recordModelStepUsage(Usage usage) {
    synchronized (stepLock) {
      recordModelStepUsageLocked(usage);
    }
  }

  private void recordModelStepUsageLocked(Usage usage) {
    if (!hasAnyUsage(usage)) {
      return;
    }
    long prompt = usage.getPromptTokens() == null ? 0L : Math.max(0L, usage.getPromptTokens());
    long completion =
        usage.getCompletionTokens() == null ? 0L : Math.max(0L, usage.getCompletionTokens());
    long total =
        usage.getTotalTokens() == null ? prompt + completion : Math.max(0L, usage.getTotalTokens());
    totalPromptTokens.addAndGet(prompt);
    totalCompletionTokens.addAndGet(completion);
    totalTokens.addAndGet(total);
    anyUsageRecorded.set(true);
  }

  private static boolean hasAnyUsage(Usage usage) {
    boolean result = false;
    if (usage != null) {
      int prompt = usage.getPromptTokens() == null ? 0 : usage.getPromptTokens();
      int completion = usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens();
      int total = usage.getTotalTokens() == null ? 0 : usage.getTotalTokens();
      result = prompt > 0 || completion > 0 || total > 0;
    }
    return result;
  }

  Usage accumulatedUsageSnapshot() {
    synchronized (stepLock) {
      if (activeStep != null) {
        activeStep.commitTo(this);
      }
      Usage result = null;
      if (anyUsageRecorded.get()) {
        long prompt = totalPromptTokens.get();
        long completion = totalCompletionTokens.get();
        long total = totalTokens.get();
        result =
            new TurnExecutionBudget.AggregatedUsage(
                (int) Math.min(Integer.MAX_VALUE, prompt),
                (int) Math.min(Integer.MAX_VALUE, completion),
                (int) Math.min(Integer.MAX_VALUE, total),
                prompt,
                completion,
                total);
      }
      return result;
    }
  }

  void addToolEvidence(String toolName, String summary) {
    if (summary == null || summary.isBlank()) {
      return;
    }
    String normalized = summary.length() > 300 ? summary.substring(0, 300) + "..." : summary;
    synchronized (toolEvidenceSnippets) {
      if (toolEvidenceSnippets.size() < 8) {
        toolEvidenceSnippets.add(toolName + ": " + normalized);
      }
    }
  }

  List<String> toolEvidenceSnippets() {
    synchronized (toolEvidenceSnippets) {
      return List.copyOf(toolEvidenceSnippets);
    }
  }

  AiDraftResult computeDraftIdempotently(String key, Supplier<AiDraftResult> supplier) {
    AiDraftResult existing = draftIdempotencyCache.get(key);
    AiDraftResult result;
    if (existing != null) {
      result = existing;
    } else {
      Object lock = draftIdempotencyLocks.computeIfAbsent(key, ignored -> new Object());
      synchronized (lock) {
        existing = draftIdempotencyCache.get(key);
        if (existing != null) {
          result = existing;
        } else {
          result = supplier.get();
          if (result != null && result.getPendingId() != null) {
            draftIdempotencyCache.put(key, result);
          }
        }
      }
    }
    return result;
  }

  void registerScope(TurnExecutionDeadlineHolder.DeadlineScope scope, boolean alreadyCancelled) {
    if (scope != null) {
      if (alreadyCancelled) {
        scope.cancel();
      } else {
        activeScopes.add(scope);
      }
    }
  }

  void unregisterScope(TurnExecutionDeadlineHolder.DeadlineScope scope) {
    if (scope != null) {
      activeScopes.remove(scope);
    }
  }

  void cancelAllActive() {
    for (TurnExecutionDeadlineHolder.DeadlineScope scope : activeScopes) {
      scope.cancel();
    }
    activeScopes.clear();
  }

  /** 单次模型调用的有效 usage 快照持有器：流中持续更新最新快照，与账本共享同步边界且仅在累计完成后标记已提交。 */
  static final class StepUsageTracker {
    private final Object lock;
    private volatile boolean committed;
    private volatile Usage latestSnapshot;

    StepUsageTracker() {
      this(null);
    }

    StepUsageTracker(TurnExecutionUsageLedger owner) {
      this.lock = owner == null ? this : owner.stepLock;
    }

    void update(Usage usage) {
      synchronized (lock) {
        if (!committed && usage != null) {
          this.latestSnapshot = usage;
        }
      }
    }

    Usage latestSnapshot() {
      synchronized (lock) {
        return latestSnapshot;
      }
    }

    void commitTo(TurnExecutionUsageLedger ledger) {
      if (ledger == null) {
        return;
      }
      synchronized (ledger.stepLock) {
        if (!committed) {
          ledger.recordModelStepUsageLocked(latestSnapshot);
          committed = true;
        }
      }
    }
  }
}
