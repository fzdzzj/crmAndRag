package com.slz.crm.server.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.slz.crm.platform.contract.BypassTaskExecutor;
import com.slz.crm.platform.contract.ModelCallResult;
import com.slz.crm.platform.contract.ModelProvider;
import com.slz.crm.platform.contract.TokenUsageRecord;
import com.slz.crm.platform.contract.TokenUsageRecorder;
import com.slz.crm.platform.contract.TokenUsageType;
import com.slz.crm.pojo.entity.AiConversationMemoryEntity;
import com.slz.crm.pojo.entity.AiMessageEntity;
import com.slz.crm.server.properties.AiProperties;
import com.slz.crm.server.service.AiConversationMemoryService;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 会话记忆加工编排器（基于消息覆盖位置的增量摘要 + 单值意图 + 检索事实）。
 *
 * <p>单副本假设：无锁单机调度（Spring @Scheduled，无分布式锁），多副本部署会重复清理与重复加工会话记忆
 */
@Slf4j
@Component
@ConditionalOnProperty(
    name = "crm.ai.scheduled-enabled",
    havingValue = "true",
    matchIfMissing = true)
public class AiMemoryOrchestrator {

  private static final int DEFAULT_HISTORY_ROUNDS = 10;
  private static final int SUMMARY_HISTORY_SCAN_EXTRA = 60;
  private static final int SUMMARY_MAX_CHARS = 2000;
  private static final int INTENT_MAX_CHARS = 200;
  private static final int MAX_FACTS = 8;
  private static final int MAX_FACTS_PER_UPDATE = 3;
  private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

  @Autowired private AiConversationMemoryService memoryService;

  @Autowired(required = false)
  private AiProperties aiProperties;

  @Autowired(required = false)
  private ObjectProvider<BypassTaskExecutor> bypassExecutorProvider;

  @Autowired(required = false)
  private ObjectProvider<ModelProvider> modelProviderProvider;

  @Autowired(required = false)
  private ObjectProvider<TokenUsageRecorder> tokenUsageRecorderProvider;

  @Value("${crm.ai.memory-ttl-seconds:1800}")
  private long memoryTtlSeconds = 1800;

  @Value("${crm.ai.memory-fact-score-threshold:0.75}")
  private double memoryFactScoreThreshold = 0.75;

  private final Map<Long, AtomicBoolean> summaryInFlight = new ConcurrentHashMap<>();
  private final Map<Long, AtomicBoolean> intentInFlight = new ConcurrentHashMap<>();
  private final IncrementalSummarySupport summarySupport = new IncrementalSummarySupport();

  /** 一轮回答完成后触发加工；主答线程只做 CAS/提交，绝不等待模型调用。 */
  public void onRoundCompleted(
      Long sessionId, Long userId, String userMessage, String assistantAnswer) {
    if (sessionId == null
        || userMessage == null
        || userMessage.isBlank()
        || assistantAnswer == null
        || assistantAnswer.isBlank()) {
      return;
    }
    memoryService.ensureMemory(sessionId, userId);
    triggerSummary(sessionId, userId);
    triggerIntent(sessionId, userId, userMessage);
  }

  /** 从检索 top1 片段提取原文事实；低于阈值的片段不污染长期记忆。 */
  public void updateFactsFromTopMatch(
      Long sessionId, Long userId, String excerpt, Double relevanceScore) {
    if (sessionId == null
        || relevanceScore == null
        || relevanceScore < memoryFactScoreThreshold
        || excerpt == null
        || excerpt.isBlank()) {
      return;
    }
    List<String> extracted =
        excerpt
            .lines()
            .map(String::trim)
            .filter(line -> !line.isBlank())
            .limit(MAX_FACTS_PER_UPDATE)
            .toList();
    if (!extracted.isEmpty()) {
      memoryService.ensureMemory(sessionId, userId);
      AiConversationMemoryEntity memory = memoryService.findBySessionId(sessionId);
      if (memory != null) {
        persistExtractedFacts(sessionId, memory, extracted);
      }
    }
  }

  private void persistExtractedFacts(
      Long sessionId, AiConversationMemoryEntity memory, List<String> extracted) {
    List<String> facts = parseFacts(memory.getFacts());
    for (String fact : extracted) {
      if (!facts.contains(fact)) {
        facts.add(fact);
      }
    }
    while (facts.size() > MAX_FACTS) {
      facts.remove(0);
    }
    try {
      memory.setFacts(OBJECT_MAPPER.writeValueAsString(facts));
      memoryService.updateMemory(memory);
    } catch (JsonProcessingException exception) {
      log.warn("AI 会话事实序列化失败，跳过更新: sessionId={}", sessionId, exception);
    }
  }

  /** 清理长期未更新的记忆加工品；只回收确实删除或失效的记忆对应的游标，保住活跃会话游标与在途摘要。 */
  @Scheduled(fixedDelayString = "${crm.ai.memory-cleanup-interval-ms:300000}")
  public void cleanupExpiredMemories() {
    memoryService.deleteExpiredBefore(LocalDateTime.now().minusSeconds(memoryTtlSeconds));
    summarySupport.reconcileCursorsAfterCleanup(memoryService);
  }

  /** 返回当前进程记录的会话摘要覆盖消息 ID（0 表示尚未覆盖任何出窗消息）。 */
  public long getSummaryCoveredMessageId(Long sessionId) {
    return summarySupport.getCoveredMessageId(sessionId);
  }

  private List<String> parseFacts(String factsJson) {
    List<String> result;
    if (factsJson == null || factsJson.isBlank()) {
      result = new ArrayList<>();
    } else {
      try {
        List<String> facts =
            OBJECT_MAPPER.readValue(factsJson, new TypeReference<List<String>>() {});
        result = new ArrayList<>(facts == null ? List.of() : facts);
      } catch (JsonProcessingException exception) {
        log.warn("AI 会话事实 JSON 解析失败，按空列表处理", exception);
        result = new ArrayList<>();
      }
    }
    return result;
  }

  private int rawWindowMessageLimit() {
    int rounds =
        aiProperties == null
                || aiProperties.getMaxHistoryRounds() == null
                || aiProperties.getMaxHistoryRounds() <= 0
            ? DEFAULT_HISTORY_ROUNDS
            : aiProperties.getMaxHistoryRounds();
    return rounds * 2;
  }

  private void triggerSummary(Long sessionId, Long userId) {
    int rawWindowMessages = rawWindowMessageLimit();
    List<AiMessageEntity> projection =
        memoryService.restoreRecentProjection(
            sessionId, rawWindowMessages + SUMMARY_HISTORY_SCAN_EXTRA);
    if (projection.size() > rawWindowMessages) {
      AiConversationMemoryEntity currentMemory = memoryService.findBySessionId(sessionId);
      if (currentMemory == null) {
        return;
      }
      Long expectedMemoryId = currentMemory.getId();
      List<AiMessageEntity> outOfWindow =
          projection.subList(0, projection.size() - rawWindowMessages);
      long coveredId = summarySupport.getCoveredMessageId(sessionId, expectedMemoryId);
      List<AiMessageEntity> deltaTurns =
          summarySupport.selectUncoveredCompleteTurns(outOfWindow, coveredId);
      if (!deltaTurns.isEmpty()) {
        long targetCoveredId = summarySupport.resolveTargetCursor(deltaTurns, coveredId);
        AtomicBoolean state =
            summaryInFlight.computeIfAbsent(sessionId, ignored -> new AtomicBoolean());
        if (state.compareAndSet(false, true)) {
          BypassTaskExecutor executor = getBypassExecutor();
          if (executor == null
              || !executor.tryExecute(
                  () ->
                      compressSummaryIncremental(
                          sessionId,
                          userId,
                          expectedMemoryId,
                          deltaTurns,
                          coveredId,
                          targetCoveredId,
                          state))) {
            release(summaryInFlight, sessionId, state);
          }
        }
      }
    }
  }

  private void triggerIntent(Long sessionId, Long userId, String userMessage) {
    AtomicBoolean state = intentInFlight.computeIfAbsent(sessionId, ignored -> new AtomicBoolean());
    if (!state.compareAndSet(false, true)) {
      return;
    }
    BypassTaskExecutor executor = getBypassExecutor();
    if (executor == null
        || !executor.tryExecute(() -> extractIntent(sessionId, userId, userMessage, state))) {
      release(intentInFlight, sessionId, state);
    }
  }

  private BypassTaskExecutor getBypassExecutor() {
    return bypassExecutorProvider == null ? null : bypassExecutorProvider.getIfAvailable();
  }

  @SuppressWarnings("PMD.AvoidCatchingGenericException") // LLM增量摘要外呼+持久化多源，失败保留旧摘要与旧游标
  private void compressSummaryIncremental(
      Long sessionId,
      Long userId,
      Long expectedMemoryId,
      List<AiMessageEntity> deltaTurns,
      long expectedCursor,
      long targetCoveredId,
      AtomicBoolean state) {
    try {
      AiConversationMemoryEntity current = memoryService.findBySessionId(sessionId);
      boolean validSnapshot = current != null && Objects.equals(expectedMemoryId, current.getId());
      String priorSummary = validSnapshot ? current.getSummary() : null;
      String userInput =
          !validSnapshot ? null : summarySupport.buildIncrementalInput(priorSummary, deltaTurns);
      if (userInput != null
          && summarySupport.getCoveredMessageId(sessionId, expectedMemoryId) < targetCoveredId) {
        String instruction =
            """
            请把「已有历史摘要」与「新增待合并的早期完整对话」增量合并成一份事实性历史摘要，\
            必须保留客户、合同、商机、金额、时间、关键约束与待办；不写客套话，不超过 2000 字。
            """;
        ModelCallResult<String> result =
            callModel(userId, sessionId, TokenUsageType.SUMMARY, instruction, userInput);
        String generatedSummary = AiThinkTagStripper.strip(result.content()).trim();
        if (!generatedSummary.isBlank()) {
          String summary = clampText(generatedSummary, SUMMARY_MAX_CHARS);
          summarySupport.commitWithMonotonicCursor(
              memoryService,
              sessionId,
              expectedMemoryId,
              priorSummary,
              expectedCursor,
              targetCoveredId,
              summary);
        }
      }
    } catch (Exception exception) {
      log.warn("AI 会话增量摘要加工失败，保留原摘要与覆盖位置: sessionId={}", sessionId, exception);
    } finally {
      release(summaryInFlight, sessionId, state);
    }
  }

  void commitSummaryWithMonotonicCursor(
      Long sessionId, long expectedCursor, long targetCoveredId, String summary) {
    summarySupport.commitWithMonotonicCursor(
        memoryService, sessionId, expectedCursor, targetCoveredId, summary);
  }

  @SuppressWarnings("PMD.AvoidCatchingGenericException") // LLM意图外呼+持久化多源，失败跳过本轮
  private void extractIntent(Long sessionId, Long userId, String userMessage, AtomicBoolean state) {
    try {
      String prompt =
          """
          请从用户输入中抽取当前单值业务意图，输出一行不超过 200 字的短语；\
          不要解释，不要输出 JSON。
          """;
      ModelCallResult<String> result =
          callModel(userId, sessionId, TokenUsageType.INTENT, prompt, userMessage);
      String intent =
          clampText(AiThinkTagStripper.strip(result.content()).trim(), INTENT_MAX_CHARS);
      if (!intent.isBlank()) {
        updateMemoryField(sessionId, memory -> memory.setIntent(intent));
      }
    } catch (Exception exception) {
      log.warn("AI 会话意图抽取失败，跳过本轮: sessionId={}", sessionId, exception);
    } finally {
      release(intentInFlight, sessionId, state);
    }
  }

  private ModelCallResult<String> callModel(
      Long userId, Long sessionId, TokenUsageType type, String instruction, String input) {
    ModelProvider provider =
        modelProviderProvider == null ? null : modelProviderProvider.getIfAvailable();
    if (provider == null) {
      throw new IllegalStateException("ModelProvider 未就绪");
    }
    List<Message> messages = List.of(new SystemMessage(instruction), new UserMessage(input));
    ModelCallResult<String> result = provider.chat(new Prompt(messages));
    recordUsage(userId, sessionId, type, result);
    return result;
  }

  private void updateMemoryField(
      Long sessionId, java.util.function.Consumer<AiConversationMemoryEntity> updater) {
    AiConversationMemoryEntity memory = memoryService.findBySessionId(sessionId);
    if (memory != null) {
      updater.accept(memory);
      if (!memoryService.updateMemory(memory)) {
        log.info("AI 会话记忆更新乐观锁冲突，跳过: sessionId={}", sessionId);
      }
    }
  }

  private String clampText(String text, int maxChars) {
    return text.length() > maxChars ? text.substring(0, maxChars) : text;
  }

  private void release(Map<Long, AtomicBoolean> states, Long sessionId, AtomicBoolean state) {
    state.set(false);
    states.remove(sessionId, state);
  }

  private void recordUsage(
      Long userId, Long sessionId, TokenUsageType type, ModelCallResult<String> result) {
    TokenUsageRecorder recorder =
        tokenUsageRecorderProvider == null ? null : tokenUsageRecorderProvider.getIfAvailable();
    if (recorder != null) {
      recorder.record(
          new TokenUsageRecord(
              result.model(),
              userId == null ? "user:system" : "user:" + userId,
              String.valueOf(sessionId),
              null,
              type,
              result.promptTokens(),
              result.completionTokens(),
              result.totalTokens(),
              true));
    }
  }
}
