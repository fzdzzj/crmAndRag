package com.slz.crm.server.ai;

import com.slz.crm.pojo.entity.AiConversationMemoryEntity;
import com.slz.crm.pojo.entity.AiMessageEntity;
import com.slz.crm.server.service.AiConversationMemoryService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;

/** 增量摘要游标与出窗完整轮次提取协作类。 */
@Slf4j
final class IncrementalSummarySupport {

  private final Map<Long, AtomicLong> summaryCoveredMessageIds = new ConcurrentHashMap<>();

  long getCoveredMessageId(Long sessionId) {
    AtomicLong cursor = sessionId == null ? null : summaryCoveredMessageIds.get(sessionId);
    return cursor == null ? 0L : cursor.get();
  }

  void clearAllCursors() {
    summaryCoveredMessageIds.clear();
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
    AtomicLong cursor =
        summaryCoveredMessageIds.computeIfAbsent(sessionId, ignored -> new AtomicLong(0L));
    synchronized (cursor) {
      long latestCursor = cursor.get();
      if (latestCursor >= targetCoveredId || latestCursor != expectedCursor) {
        log.info(
            "AI 会话增量摘要覆盖位置竞争跳过: sessionId={}, expected={}, latest={}, target={}",
            sessionId,
            expectedCursor,
            latestCursor,
            targetCoveredId);
      } else {
        AiConversationMemoryEntity latest = memoryService.findBySessionId(sessionId);
        if (latest != null) {
          latest.setSummary(summary);
          if (memoryService.updateMemory(latest)) {
            cursor.set(targetCoveredId);
          } else {
            log.info("AI 会话摘要更新乐观锁冲突，保持覆盖位置不变: sessionId={}", sessionId);
          }
        }
      }
    }
  }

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
