package com.slz.crm.server.ai;

import com.slz.crm.pojo.entity.AiConversationMemoryEntity;
import com.slz.crm.pojo.entity.AiMessageEntity;
import com.slz.crm.server.service.AiConversationMemoryService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;

/** 增量摘要游标与出窗完整轮次提取协作类。 */
@Slf4j
final class IncrementalSummarySupport {

  private final Map<Long, CursorEntry> summaryCoveredMessageIds = new ConcurrentHashMap<>();
  private final Map<Long, Object> sessionLocks = new ConcurrentHashMap<>();

  long getCoveredMessageId(Long sessionId) {
    CursorEntry entry = sessionId == null ? null : summaryCoveredMessageIds.get(sessionId);
    return entry == null ? 0L : entry.coveredMessageId();
  }

  long getCoveredMessageId(Long sessionId, Long memoryId) {
    CursorEntry entry = sessionId == null ? null : summaryCoveredMessageIds.get(sessionId);
    return entry != null && Objects.equals(entry.memoryId(), memoryId)
        ? entry.coveredMessageId()
        : 0L;
  }

  /** 只回收数据库已删除或已被新记忆行替换的旧游标；活跃或刚续期/重建的游标原样保留。 */
  void reconcileCursorsAfterCleanup(AiConversationMemoryService memoryService) {
    if (memoryService == null) {
      return;
    }
    for (Long sessionId : List.copyOf(summaryCoveredMessageIds.keySet())) {
      synchronized (lockForSession(sessionId)) {
        CursorEntry entry = summaryCoveredMessageIds.get(sessionId);
        if (entry != null) {
          AiConversationMemoryEntity current = memoryService.findBySessionId(sessionId);
          if (current == null || !Objects.equals(entry.memoryId(), current.getId())) {
            summaryCoveredMessageIds.remove(sessionId, entry);
          }
        }
      }
    }
  }

  /** 只挑选尚在覆盖游标之后且已形成完整问答（user + assistant）的出窗轮次。 */
  List<AiMessageEntity> selectUncoveredCompleteTurns(
      List<AiMessageEntity> outOfWindow, long coveredId) {
    List<AiMessageEntity> uncovered = new ArrayList<>();
    for (int i = 0; i < outOfWindow.size(); i++) {
      AiMessageEntity msg = outOfWindow.get(i);
      Long id = msg.getId();
      boolean afterCursor = id == null ? i >= coveredId : id > coveredId;
      if (afterCursor) {
        uncovered.add(msg);
      }
    }
    List<AiMessageEntity> completeTurns = new ArrayList<>();
    int idx = 0;
    while (idx + 1 < uncovered.size()) {
      AiMessageEntity first = uncovered.get(idx);
      AiMessageEntity second = uncovered.get(idx + 1);
      if ("user".equals(first.getRole()) && !"user".equals(second.getRole())) {
        completeTurns.add(first);
        completeTurns.add(second);
        idx += 2;
      } else {
        idx++;
      }
    }
    return completeTurns;
  }

  long resolveTargetCursor(List<AiMessageEntity> turns, long currentCursor) {
    AiMessageEntity last = turns.get(turns.size() - 1);
    return last.getId() != null ? last.getId() : currentCursor + turns.size();
  }

  String buildIncrementalInput(String priorSummary, List<AiMessageEntity> deltaTurns) {
    String deltaSource = buildSource(deltaTurns);
    String result = null;
    if (!deltaSource.isBlank()) {
      String trimmedPrior = priorSummary == null ? "" : priorSummary.trim();
      result =
          trimmedPrior.isBlank()
              ? "【新增待合并对话】\n" + deltaSource
              : "【已有历史摘要】\n" + trimmedPrior + "\n\n【新增待合并对话】\n" + deltaSource;
    }
    return result;
  }

  void commitWithMonotonicCursor(
      AiConversationMemoryService memoryService,
      Long sessionId,
      long expectedCursor,
      long targetCoveredId,
      String summary) {
    synchronized (lockForSession(sessionId)) {
      AiConversationMemoryEntity latest = memoryService.findBySessionId(sessionId);
      if (latest != null) {
        commitLocked(
            memoryService,
            sessionId,
            latest.getId(),
            latest.getSummary(),
            expectedCursor,
            targetCoveredId,
            summary,
            latest);
      }
    }
  }

  void commitWithMonotonicCursor(
      AiConversationMemoryService memoryService,
      Long sessionId,
      Long expectedMemoryId,
      String expectedPriorSummary,
      long expectedCursor,
      long targetCoveredId,
      String summary) {
    synchronized (lockForSession(sessionId)) {
      AiConversationMemoryEntity latest = memoryService.findBySessionId(sessionId);
      if (latest == null) {
        log.info("AI 会话增量摘要提交跳过（记忆已不存在）: sessionId={}", sessionId);
      } else {
        commitLocked(
            memoryService,
            sessionId,
            expectedMemoryId,
            expectedPriorSummary,
            expectedCursor,
            targetCoveredId,
            summary,
            latest);
      }
    }
  }

  private void commitLocked(
      AiConversationMemoryService memoryService,
      Long sessionId,
      Long expectedMemoryId,
      String expectedPriorSummary,
      long expectedCursor,
      long targetCoveredId,
      String summary,
      AiConversationMemoryEntity latest) {
    CursorEntry existing = summaryCoveredMessageIds.get(sessionId);
    if (!Objects.equals(expectedMemoryId, latest.getId())) {
      log.info(
          "AI 会话增量摘要记忆记录已重建，拒绝旧任务覆盖: sessionId={}, expectedMemoryId={}, latestMemoryId={}",
          sessionId,
          expectedMemoryId,
          latest.getId());
    } else if (existing != null && !Objects.equals(existing.memoryId(), expectedMemoryId)) {
      log.info(
          "AI 会话增量摘要游标归属变化，跳过旧任务: sessionId={}, expectedMemoryId={}, cursorMemoryId={}",
          sessionId,
          expectedMemoryId,
          existing.memoryId());
    } else {
      long latestCursor = existing == null ? 0L : existing.coveredMessageId();
      if (latestCursor >= targetCoveredId || latestCursor != expectedCursor) {
        log.info(
            "AI 会话增量摘要覆盖位置竞争跳过: sessionId={}, expected={}, latest={}, target={}",
            sessionId,
            expectedCursor,
            latestCursor,
            targetCoveredId);
      } else if (!Objects.equals(expectedPriorSummary, latest.getSummary())) {
        log.info("AI 会话增量摘要基础摘要已变化，拒绝旧任务覆盖: sessionId={}", sessionId);
      } else {
        latest.setSummary(summary);
        if (memoryService.updateMemory(latest)) {
          summaryCoveredMessageIds.put(sessionId, new CursorEntry(latest.getId(), targetCoveredId));
        } else {
          log.info("AI 会话摘要更新乐观锁冲突，保持覆盖位置不变: sessionId={}", sessionId);
        }
      }
    }
  }

  private Object lockForSession(Long sessionId) {
    return sessionLocks.computeIfAbsent(sessionId, ignored -> new Object());
  }

  private record CursorEntry(Long memoryId, long coveredMessageId) {}

  private String buildSource(List<AiMessageEntity> messages) {
    StringBuilder source = new StringBuilder();
    for (AiMessageEntity message : messages) {
      String content = AiThinkTagStripper.strip(message.getContent());
      if (!content.isBlank()) {
        source
            .append("user".equals(message.getRole()) ? "用户：" : "助手：")
            .append(content)
            .append('\n');
      }
    }
    return source.toString();
  }
}
