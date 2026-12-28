package com.slz.crm.server.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.slz.crm.platform.contract.BypassTaskExecutor;
import com.slz.crm.platform.contract.ModelCallResult;
import com.slz.crm.platform.contract.ModelProvider;
import com.slz.crm.platform.contract.SourceReference;
import com.slz.crm.platform.contract.TokenUsageRecorder;
import com.slz.crm.pojo.entity.AiConversationMemoryEntity;
import com.slz.crm.pojo.entity.AiMessageEntity;
import com.slz.crm.server.properties.AiProperties;
import com.slz.crm.server.service.AiConversationMemoryService;
import com.slz.crm.server.service.AiMessageService;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

/** 最终上下文统一预算、双源检索按相关度联合保留与增量摘要覆盖游标测试。 */
@DisplayName("最终上下文预算、双源一致性与增量摘要")
class FinalContextAndIncrementalSummaryTest {

  @Test
  @DisplayName("最终预算：系统约束与原始问题受保护，改写结果仅用于检索，历史按完整问答裁剪，双源按相关度优先保留且编号一致")
  void finalContextBudget_protectsSystemAndOriginalQuestion_cropsQaPairs_andRanksDualSources() {
    AiChatPromptService promptService = new AiChatPromptService();
    promptService.loadPrompts("prompts/system-prompt.txt", "prompts/session-title.txt");
    AiProperties props = new AiProperties();
    props.setMaxHistoryRounds(10);
    AiMessageService messageService = mock(AiMessageService.class);
    List<AiMessageEntity> historyDesc = new ArrayList<>();
    // 3 轮历史问答（时间正序由 reverse 得到）
    historyDesc.add(msg(6L, "assistant", "第3轮回答：" + "丙".repeat(120)));
    historyDesc.add(msg(5L, "user", "第3轮提问：" + "丙".repeat(80)));
    historyDesc.add(msg(4L, "assistant", "第2轮回答：" + "乙".repeat(120)));
    historyDesc.add(msg(3L, "user", "第2轮提问：" + "乙".repeat(80)));
    historyDesc.add(msg(2L, "assistant", "第1轮回答：" + "甲".repeat(120)));
    historyDesc.add(msg(1L, "user", "第1轮提问：" + "甲".repeat(80)));
    when(messageService.listRecentContextMessages(9L, 20)).thenReturn(historyDesc);

    ReflectionTestUtils.setField(promptService, "aiProperties", props);
    ReflectionTestUtils.setField(promptService, "aiMessageService", messageService);
    ReflectionTestUtils.setField(
        promptService, "shortQuestionRewriter", new AiShortQuestionRewriter());
    ReflectionTestUtils.setField(promptService, "promptMaxChars", 800);

    AiConversationMemoryEntity memory = new AiConversationMemoryEntity();
    memory.setIntent("续约合同");
    AiShortQuestionRewriter rewriter = new AiShortQuestionRewriter();
    AiShortQuestionRewriter.RewrittenQuestion rewritten =
        rewriter.rewrite("然后呢", memory, msg(5L, "user", "前文问题"));
    AiChatPromptService.PreparedTurn prepared =
        new AiChatPromptService.PreparedTurn(
            9L, memory, rewritten.clarifyRequired(), rewritten.query(), "然后呢");
    // 改写问句含锚点，原始问题保持原样
    assertThat(prepared.rewrittenQuery()).contains("续约合同").contains("然后呢");
    assertThat(prepared.originalMessage()).isEqualTo("然后呢");

    // 双源检索：知识 2 条（0.45, 0.92） + 业务 2 条（0.88, 0.30）
    SourceReference k1 =
        new SourceReference("TEXT", "hybrid", "手册A.pdf", "d1", "c1", 0, 1, null, "低分知识片段", 0.45D);
    SourceReference k2 =
        new SourceReference("TEXT", "hybrid", "手册B.pdf", "d2", "c2", 1, 2, null, "高分知识片段", 0.92D);
    SourceReference b1 =
        new SourceReference(
            "CUSTOMER",
            "vector",
            "华东客户",
            "101",
            "CUSTOMER_COMPANY:101",
            0,
            null,
            null,
            "高分业务片段",
            0.88D);
    SourceReference b2 =
        new SourceReference(
            "CONTRACT", "vector", "旧合同", "202", "CONTRACT:202", 0, null, null, "低分业务片段", 0.30D);
    String combinedContext =
        "【知识库检索】请优先使用以下片段；引用承重结论时在句尾使用 [编号]，片段未支撑的内容不要编造来源。\n\n"
            + "[1] "
            + "知识弱匹配"
            + "x".repeat(420)
            + "\n[2] 知识强核心条款：交付验收周期不超过15天\n\n"
            + "【业务数据检索】以下是权限范围内的客户、商业活动、销售商机、合同与跟进任务数据片段；"
            + "引用承重结论时在句尾使用 [编号]，片段未支撑的内容不要编造来源。\n\n"
            + "[3] 业务强关联：华东客户合同金额120万\n"
            + "[4] "
            + "业务弱关联"
            + "y".repeat(420);
    AiChatKnowledgeRetrievalService.RetrievalOutcome outcome =
        new AiChatKnowledgeRetrievalService.RetrievalOutcome(
            combinedContext,
            List.of(k1, k2, b1, b2),
            AiChatKnowledgeRetrievalService.RetrievalStatus.HIT);

    Optional<AiChatImageUnderstandingService.UnderstandingContext> imageCtx =
        Optional.of(
            new AiChatImageUnderstandingService.UnderstandingContext(
                "发票金额120万", "图片摘要", List.of("华东客户"), "聚焦摘要", null));

    FinalContextAssembler.AssembledContext assembled =
        FinalContextAssembler.assemble(promptService, 9L, prepared, imageCtx, outcome);

    List<Message> finalMsgs = assembled.messages();
    // 1. 受保护系统约束与原始问题完整保留（不得包含改写拼接词）
    assertThat(finalMsgs.get(0)).isInstanceOf(SystemMessage.class);
    assertThat(finalMsgs.get(finalMsgs.size() - 1)).isInstanceOf(UserMessage.class);
    assertThat(finalMsgs.get(finalMsgs.size() - 1).getText()).isEqualTo("然后呢");

    // 2. 历史按完整问答对裁剪：去掉前缀系统/图片/检索后，剩余历史必须成对出现（User 后必紧跟 Assistant）
    List<Message> historyPart = new ArrayList<>();
    for (int i = 0; i < finalMsgs.size() - 1; i++) {
      if (!(finalMsgs.get(i) instanceof SystemMessage)) {
        historyPart.add(finalMsgs.get(i));
      }
    }
    assertThat(historyPart.size() % 2).isZero();
    for (int i = 0; i < historyPart.size(); i += 2) {
      assertThat(historyPart.get(i)).isInstanceOf(UserMessage.class);
      assertThat(historyPart.get(i + 1)).isInstanceOf(AssistantMessage.class);
    }

    // 3. 双源超限联合按相关度保留：高分 k2(0.92) 与 b1(0.88) 必须先于低分保留，且编号连续 [1], [2] 与 finalSources 一致
    assertThat(assembled.finalSources()).containsExactly(k2, b1);
    assertThat(assembled.finalRetrievalContext()).contains("[1] 知识强核心条款").contains("[2] 业务强关联");
    assertThat(assembled.finalRetrievalContext()).doesNotContain("[3]").doesNotContain("知识弱匹配");
  }

  @Test
  @DisplayName("增量摘要：优先摘要出窗完整轮次、单调推进游标、抗乱序/失败并兼容旧会话、早约束出窗后可恢复")
  @SuppressWarnings("unchecked")
  void incrementalSummary_summarizesEvictedTurnsMonotonically_handlesFailuresRacesAndLegacy() {
    AiConversationMemoryService memoryService = mock(AiConversationMemoryService.class);
    BypassTaskExecutor bypassExecutor =
        task -> {
          task.run();
          return true;
        };
    ModelProvider modelProvider = mock(ModelProvider.class);
    TokenUsageRecorder recorder = mock(TokenUsageRecorder.class);

    ObjectProvider<BypassTaskExecutor> bypassProvider = mock(ObjectProvider.class);
    ObjectProvider<ModelProvider> modelProviderProvider = mock(ObjectProvider.class);
    ObjectProvider<TokenUsageRecorder> recorderProvider = mock(ObjectProvider.class);
    when(bypassProvider.getIfAvailable()).thenReturn(bypassExecutor);
    when(modelProviderProvider.getIfAvailable()).thenReturn(modelProvider);
    when(recorderProvider.getIfAvailable()).thenReturn(recorder);

    AiProperties props = new AiProperties();
    props.setMaxHistoryRounds(2); // 原文窗口 = 4 条消息（2 轮），便于长会话出窗验证

    AiMemoryOrchestrator orchestrator = new AiMemoryOrchestrator();
    ReflectionTestUtils.setField(orchestrator, "memoryService", memoryService);
    ReflectionTestUtils.setField(orchestrator, "aiProperties", props);
    ReflectionTestUtils.setField(orchestrator, "bypassExecutorProvider", bypassProvider);
    ReflectionTestUtils.setField(orchestrator, "modelProviderProvider", modelProviderProvider);
    ReflectionTestUtils.setField(orchestrator, "tokenUsageRecorderProvider", recorderProvider);

    AiConversationMemoryEntity mem = new AiConversationMemoryEntity();
    mem.setId(1L);
    mem.setSessionId(100L);
    mem.setUserId(42L);
    // 旧会话兼容：已有旧摘要且游标初始为 0
    mem.setSummary("旧背景：客户偏好季度付款");
    mem.setVersion(1);
    when(memoryService.ensureMemory(100L, 42L)).thenReturn(mem);
    when(memoryService.findBySessionId(100L)).thenReturn(mem);
    when(memoryService.updateMemory(any())).thenReturn(true);

    // 6 条消息（3 轮）：前 2 条（id=1,2）已出窗且含早期约束，后 4 条（id=3..6）仍在原文窗口
    List<AiMessageEntity> sixMsgs =
        List.of(
            msg(1L, "user", "早期约束：严禁分批发货"),
            msg(2L, "assistant", "收到，合同必须整批交付"),
            msg(3L, "user", "第2轮问"),
            msg(4L, "assistant", "第2轮答"),
            msg(5L, "user", "第3轮问"),
            msg(6L, "assistant", "第3轮答"));
    when(memoryService.restoreRecentProjection(100L, 64)).thenReturn(sixMsgs);

    // 第 1 次摘要调用失败 → 保留旧摘要与游标=0
    AtomicInteger calls = new AtomicInteger(0);
    when(modelProvider.chat(any(Prompt.class)))
        .thenAnswer(
            inv -> {
              int c = calls.incrementAndGet();
              Prompt p = inv.getArgument(0);
              String text = p.getContents();
              if (c == 1) {
                throw new IllegalStateException("摘要模型瞬时超时");
              }
              if (c == 2) {
                // 增量摘要输入必须包含已有旧摘要与出窗轮次（id=1,2），不得包含仍在窗口内的第3轮问
                assertThat(text).contains("旧背景：客户偏好季度付款").contains("严禁分批发货");
                assertThat(text).doesNotContain("第3轮问");
                return ModelCallResult.ofText("客户偏好季度付款；早期约束：严禁分批发货。", "qwen-plus", 10L, 10L, 20L);
              }
              if (c == 3) {
                return ModelCallResult.ofText(
                    "客户偏好季度付款；早期约束：严禁分批发货；第2轮已完成。", "qwen-plus", 10L, 10L, 20L);
              }
              return ModelCallResult.ofText("提取意图", "qwen-plus", 5L, 5L, 10L);
            });

    // 第 1 次触发：摘要失败 + 意图调用成功(c=4? wait: triggerSummary fails at c=1, triggerIntent calls at c=2!
    // Adjust check)
    // 为精确分离 INTENT 与 SUMMARY，先单独调用 triggerSummary 再验证
    ReflectionTestUtils.invokeMethod(orchestrator, "triggerSummary", 100L, 42L);
    assertThat(orchestrator.getSummaryCoveredMessageId(100L)).isZero();
    assertThat(mem.getSummary()).isEqualTo("旧背景：客户偏好季度付款");

    // 第 2 次重试：成功摘要出窗 id=1,2，游标推进到 2，早期约束恢复到 memory.summary
    ReflectionTestUtils.invokeMethod(orchestrator, "triggerSummary", 100L, 42L);
    assertThat(orchestrator.getSummaryCoveredMessageId(100L)).isEqualTo(2L);
    assertThat(mem.getSummary()).contains("严禁分批发货");

    // 同一消息快照再次触发 → 因 cursor=2 已覆盖全部出窗消息，跳过（不重复占用/调用模型）
    int callsAfterSecond = calls.get();
    ReflectionTestUtils.invokeMethod(orchestrator, "triggerSummary", 100L, 42L);
    assertThat(calls.get()).isEqualTo(callsAfterSecond);

    // 乱序竞态防回退：模拟过期异步任务试图提交更旧游标 target=1（expected=0）→ 必须拒绝覆盖
    ReflectionTestUtils.invokeMethod(
        orchestrator, "commitSummaryWithMonotonicCursor", 100L, 0L, 1L, "过时摘要不得覆盖");
    assertThat(orchestrator.getSummaryCoveredMessageId(100L)).isEqualTo(2L);
    assertThat(mem.getSummary()).doesNotContain("过时摘要不得覆盖");

    // 新一轮消息入库（8 条）：id=3,4 出窗，仅对 id=3,4 做增量合并，游标单调推进到 4
    List<AiMessageEntity> eightMsgs = new ArrayList<>(sixMsgs);
    eightMsgs.add(msg(7L, "user", "第4轮问"));
    eightMsgs.add(msg(8L, "assistant", "第4轮答"));
    when(memoryService.restoreRecentProjection(100L, 64)).thenReturn(eightMsgs);
    ReflectionTestUtils.invokeMethod(orchestrator, "triggerSummary", 100L, 42L);
    assertThat(orchestrator.getSummaryCoveredMessageId(100L)).isEqualTo(4L);
    assertThat(mem.getSummary()).contains("第2轮已完成");

    // 验证原文窗口仅保留最近 2 轮（id=5..8），而早期约束通过 memory.summary 注入系统提示词成功恢复
    AiChatPromptService promptService = new AiChatPromptService();
    promptService.loadPrompts("prompts/system-prompt.txt", "prompts/session-title.txt");
    AiMessageService msgSvc = mock(AiMessageService.class);
    List<AiMessageEntity> recentDesc =
        new ArrayList<>(
            List.of(
                msg(8L, "assistant", "第4轮答"),
                msg(7L, "user", "第4轮问"),
                msg(6L, "assistant", "第3轮答"),
                msg(5L, "user", "第3轮问")));
    when(msgSvc.listRecentContextMessages(100L, 4)).thenReturn(recentDesc);
    ReflectionTestUtils.setField(promptService, "aiProperties", props);
    ReflectionTestUtils.setField(promptService, "aiMessageService", msgSvc);
    ReflectionTestUtils.setField(
        promptService, "shortQuestionRewriter", new AiShortQuestionRewriter());
    AiChatPromptService.PreparedTurn pt =
        new AiChatPromptService.PreparedTurn(100L, mem, false, "现在交付怎么安排", "现在交付怎么安排");
    List<Message> built = promptService.buildMessages(100L, pt, null).messages();
    assertThat(built.get(0).getText()).contains("严禁分批发货");
    assertThat(Collections.frequency(built.stream().map(Message::getText).toList(), "第4轮答"))
        .isEqualTo(1);
    verify(recorder, never()).record(null);
  }

  @Test
  @DisplayName("R3清理：同次清理只回收过期会话游标，保住活跃会话游标、在途摘要与并发续期/重建游标，且旧任务不覆盖新记录")
  @SuppressWarnings("unchecked")
  void
      cleanupExpiredMemories_preservesActiveInFlightRenewedAndRebuiltCursors_andBlocksStaleOverwrite()
          throws Exception {
    AiConversationMemoryService memoryService = mock(AiConversationMemoryService.class);
    ModelProvider modelProvider = mock(ModelProvider.class);
    TokenUsageRecorder recorder = mock(TokenUsageRecorder.class);

    // 异步可控 BypassTaskExecutor，便于制造在途摘要与并发重建窗口
    java.util.concurrent.ExecutorService asyncPool =
        java.util.concurrent.Executors.newFixedThreadPool(2);
    BypassTaskExecutor asyncBypass =
        task -> {
          asyncPool.submit(task);
          return true;
        };

    ObjectProvider<BypassTaskExecutor> bypassProvider = mock(ObjectProvider.class);
    ObjectProvider<ModelProvider> modelProviderProvider = mock(ObjectProvider.class);
    ObjectProvider<TokenUsageRecorder> recorderProvider = mock(ObjectProvider.class);
    when(bypassProvider.getIfAvailable()).thenReturn(asyncBypass);
    when(modelProviderProvider.getIfAvailable()).thenReturn(modelProvider);
    when(recorderProvider.getIfAvailable()).thenReturn(recorder);

    AiProperties props = new AiProperties();
    props.setMaxHistoryRounds(1); // 原文窗口 = 2 条，方便出窗

    AiMemoryOrchestrator orchestrator = new AiMemoryOrchestrator();
    ReflectionTestUtils.setField(orchestrator, "memoryService", memoryService);
    ReflectionTestUtils.setField(orchestrator, "aiProperties", props);
    ReflectionTestUtils.setField(orchestrator, "bypassExecutorProvider", bypassProvider);
    ReflectionTestUtils.setField(orchestrator, "modelProviderProvider", modelProviderProvider);
    ReflectionTestUtils.setField(orchestrator, "tokenUsageRecorderProvider", recorderProvider);

    // 会话 1：活跃（始终存活），已有游标=2，且有第2轮在途摘要（target=4）
    AiConversationMemoryEntity activeMem = new AiConversationMemoryEntity();
    activeMem.setId(10L);
    activeMem.setSessionId(1L);
    activeMem.setSummary("活跃已有摘要");
    activeMem.setVersion(1);

    // 会话 2：过期，清理后被删除
    AiConversationMemoryEntity expiredMem = new AiConversationMemoryEntity();
    expiredMem.setId(20L);
    expiredMem.setSessionId(2L);
    expiredMem.setSummary("过期摘要");
    expiredMem.setVersion(1);

    // 会话 3：清理期间刚续期，未被真实删除
    AiConversationMemoryEntity renewedMem = new AiConversationMemoryEntity();
    renewedMem.setId(30L);
    renewedMem.setSessionId(3L);
    renewedMem.setSummary("刚续期摘要");
    renewedMem.setVersion(1);

    // 会话 4：旧记录 id=40 过期被删，同时新请求重建了 id=41 并运行旧任务（来自 id=40）与新任务（来自 id=41）
    AiConversationMemoryEntity oldMem4 = new AiConversationMemoryEntity();
    oldMem4.setId(40L);
    oldMem4.setSessionId(4L);
    oldMem4.setSummary("会话4旧摘要");
    oldMem4.setVersion(1);

    AiConversationMemoryEntity rebuiltMem4 = new AiConversationMemoryEntity();
    rebuiltMem4.setId(41L);
    rebuiltMem4.setSessionId(4L);
    rebuiltMem4.setSummary("会话4新摘要");
    rebuiltMem4.setVersion(1);

    java.util.concurrent.atomic.AtomicReference<AiConversationMemoryEntity> mem2Ref =
        new java.util.concurrent.atomic.AtomicReference<>(expiredMem);
    java.util.concurrent.atomic.AtomicReference<AiConversationMemoryEntity> mem4Ref =
        new java.util.concurrent.atomic.AtomicReference<>(oldMem4);

    when(memoryService.findBySessionId(1L)).thenReturn(activeMem);
    when(memoryService.findBySessionId(2L)).thenAnswer(inv -> mem2Ref.get());
    when(memoryService.findBySessionId(3L)).thenReturn(renewedMem);
    when(memoryService.findBySessionId(4L)).thenAnswer(inv -> mem4Ref.get());
    when(memoryService.updateMemory(any())).thenReturn(true);

    List<AiMessageEntity> s1Msgs4 =
        List.of(
            msg(1L, "user", "s1-q1"),
            msg(2L, "assistant", "s1-a1"),
            msg(3L, "user", "s1-q2"),
            msg(4L, "assistant", "s1-a2"));
    List<AiMessageEntity> s1Msgs6 =
        List.of(
            msg(1L, "user", "s1-q1"),
            msg(2L, "assistant", "s1-a1"),
            msg(3L, "user", "s1-q2"),
            msg(4L, "assistant", "s1-a2"),
            msg(5L, "user", "s1-q3"),
            msg(6L, "assistant", "s1-a3"));
    List<AiMessageEntity> s2Msgs =
        List.of(
            msg(10L, "user", "s2-q1"),
            msg(11L, "assistant", "s2-a1"),
            msg(12L, "user", "s2-q2"),
            msg(13L, "assistant", "s2-a2"));
    List<AiMessageEntity> s3Msgs =
        List.of(
            msg(20L, "user", "s3-q1"),
            msg(21L, "assistant", "s3-a1"),
            msg(22L, "user", "s3-q2"),
            msg(23L, "assistant", "s3-a2"));
    List<AiMessageEntity> s4Msgs =
        List.of(
            msg(30L, "user", "s4-q1"),
            msg(31L, "assistant", "s4-a1"),
            msg(32L, "user", "s4-q2"),
            msg(33L, "assistant", "s4-a2"));

    java.util.concurrent.atomic.AtomicReference<List<AiMessageEntity>> s1Proj =
        new java.util.concurrent.atomic.AtomicReference<>(s1Msgs4);
    when(memoryService.restoreRecentProjection(1L, 62)).thenAnswer(inv -> s1Proj.get());
    when(memoryService.restoreRecentProjection(2L, 62)).thenReturn(s2Msgs);
    when(memoryService.restoreRecentProjection(3L, 62)).thenReturn(s3Msgs);
    when(memoryService.restoreRecentProjection(4L, 62)).thenReturn(s4Msgs);

    java.util.concurrent.CountDownLatch s1InFlightStarted =
        new java.util.concurrent.CountDownLatch(1);
    java.util.concurrent.CountDownLatch s1InFlightRelease =
        new java.util.concurrent.CountDownLatch(1);
    java.util.concurrent.CountDownLatch s4OldStarted = new java.util.concurrent.CountDownLatch(1);
    java.util.concurrent.CountDownLatch s4OldRelease = new java.util.concurrent.CountDownLatch(1);
    AtomicInteger s1ModelCalls = new AtomicInteger(0);
    AtomicInteger s3ModelCalls = new AtomicInteger(0);

    when(modelProvider.chat(any(Prompt.class)))
        .thenAnswer(
            inv -> {
              String content = inv.<Prompt>getArgument(0).getContents();
              if (content.contains("s1-q2")) {
                s1ModelCalls.incrementAndGet();
                s1InFlightStarted.countDown();
                s1InFlightRelease.await(5, java.util.concurrent.TimeUnit.SECONDS);
                return ModelCallResult.ofText("活跃第2轮增量摘要", "qwen-plus", 5L, 5L, 10L);
              }
              if (content.contains("s1-q1")) {
                s1ModelCalls.incrementAndGet();
                return ModelCallResult.ofText("活跃第1轮摘要", "qwen-plus", 5L, 5L, 10L);
              }
              if (content.contains("s2-q1")) {
                return ModelCallResult.ofText("过期摘要更新", "qwen-plus", 5L, 5L, 10L);
              }
              if (content.contains("s3-q1")) {
                s3ModelCalls.incrementAndGet();
                return ModelCallResult.ofText("续期摘要更新", "qwen-plus", 5L, 5L, 10L);
              }
              if (content.contains("s4-q1")) {
                s4OldStarted.countDown();
                s4OldRelease.await(5, java.util.concurrent.TimeUnit.SECONDS);
                return ModelCallResult.ofText("过期旧任务摘要_不得覆盖", "qwen-plus", 5L, 5L, 10L);
              }
              return ModelCallResult.ofText("其他摘要", "qwen-plus", 5L, 5L, 10L);
            });

    try {
      // 先完成会话 1 第1轮（游标->2）、会话 2（游标->11）、会话 3（游标->21）
      ReflectionTestUtils.invokeMethod(orchestrator, "triggerSummary", 1L, 42L);
      ReflectionTestUtils.invokeMethod(orchestrator, "triggerSummary", 2L, 42L);
      ReflectionTestUtils.invokeMethod(orchestrator, "triggerSummary", 3L, 42L);
      waitUntil(() -> orchestrator.getSummaryCoveredMessageId(1L) == 2L);
      waitUntil(() -> orchestrator.getSummaryCoveredMessageId(2L) == 11L);
      waitUntil(() -> orchestrator.getSummaryCoveredMessageId(3L) == 21L);

      // 触发会话 1 的在途第2轮摘要，以及会话 4 旧记录 id=40 的异步摘要
      s1Proj.set(s1Msgs6);
      ReflectionTestUtils.invokeMethod(orchestrator, "triggerSummary", 1L, 42L);
      ReflectionTestUtils.invokeMethod(orchestrator, "triggerSummary", 4L, 42L);
      assertThat(s1InFlightStarted.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
      assertThat(s4OldStarted.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

      // 模拟清理：仅删除过期会话 2（mem2Ref->null）与旧记录 40（mem4Ref->rebuiltMem4）；会话 1 与刚续期的会话 3 仍存活
      when(memoryService.deleteExpiredBefore(any()))
          .thenAnswer(
              inv -> {
                mem2Ref.set(null);
                mem4Ref.set(rebuiltMem4);
                return true;
              });

      orchestrator.cleanupExpiredMemories();

      // 释放会话 1 在途摘要与会话 4 旧任务
      s1InFlightRelease.countDown();
      s4OldRelease.countDown();
      waitUntil(() -> orchestrator.getSummaryCoveredMessageId(1L) == 4L);

      // 1. 过期会话 2 游标被回收；活跃会话 1 游标保住且在途摘要顺利合入（游标推进到 4）；刚续期会话 3 游标未丢失
      assertThat(orchestrator.getSummaryCoveredMessageId(2L)).isZero();
      assertThat(orchestrator.getSummaryCoveredMessageId(1L)).isEqualTo(4L);
      assertThat(activeMem.getSummary()).isEqualTo("活跃第2轮增量摘要");
      assertThat(orchestrator.getSummaryCoveredMessageId(3L)).isEqualTo(21L);

      // 2. 会话 4 旧任务（基于 id=40）完成时绝不得覆盖已重建的 id=41 新记录
      Thread.sleep(100L);
      assertThat(rebuiltMem4.getSummary()).isEqualTo("会话4新摘要");
      assertThat(orchestrator.getSummaryCoveredMessageId(4L)).isZero();

      // 3. 再次触发活跃会话 1 与续期会话 3，已覆盖消息不得被重复摘要
      int s1CallsBefore = s1ModelCalls.get();
      int s3CallsBefore = s3ModelCalls.get();
      ReflectionTestUtils.invokeMethod(orchestrator, "triggerSummary", 1L, 42L);
      ReflectionTestUtils.invokeMethod(orchestrator, "triggerSummary", 3L, 42L);
      Thread.sleep(100L);
      assertThat(s1ModelCalls.get()).isEqualTo(s1CallsBefore);
      assertThat(s3ModelCalls.get()).isEqualTo(s3CallsBefore);

      // 4. 清理删除旧记录后并发重建并提交新游标（id=41 在清理核对游标前已完成摘要），新游标不得被旧清理误删
      java.util.concurrent.CountDownLatch cleanupEnteredDelete =
          new java.util.concurrent.CountDownLatch(1);
      java.util.concurrent.CountDownLatch cleanupAllowReconcile =
          new java.util.concurrent.CountDownLatch(1);
      AiConversationMemoryEntity rebuiltMem5 = new AiConversationMemoryEntity();
      rebuiltMem5.setId(51L);
      rebuiltMem5.setSessionId(5L);
      rebuiltMem5.setSummary("新建记录51");
      rebuiltMem5.setVersion(1);
      java.util.concurrent.atomic.AtomicReference<AiConversationMemoryEntity> mem5Ref =
          new java.util.concurrent.atomic.AtomicReference<>(rebuiltMem5);
      when(memoryService.findBySessionId(5L)).thenAnswer(inv -> mem5Ref.get());
      List<AiMessageEntity> s5Msgs =
          List.of(
              msg(40L, "user", "s5-q1"),
              msg(41L, "assistant", "s5-a1"),
              msg(42L, "user", "s5-q2"),
              msg(43L, "assistant", "s5-a2"));
      when(memoryService.restoreRecentProjection(5L, 62)).thenReturn(s5Msgs);

      when(memoryService.deleteExpiredBefore(any()))
          .thenAnswer(
              inv -> {
                cleanupEnteredDelete.countDown();
                cleanupAllowReconcile.await(5, java.util.concurrent.TimeUnit.SECONDS);
                return true;
              });
      java.util.concurrent.Future<?> cleanupFuture =
          asyncPool.submit(orchestrator::cleanupExpiredMemories);
      assertThat(cleanupEnteredDelete.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
      // 模拟清理删除后、核对前，会话 5 已重建 id=51 并提交新游标 41L
      ReflectionTestUtils.invokeMethod(orchestrator, "triggerSummary", 5L, 42L);
      waitUntil(() -> orchestrator.getSummaryCoveredMessageId(5L) == 41L);
      cleanupAllowReconcile.countDown();
      cleanupFuture.get(5, java.util.concurrent.TimeUnit.SECONDS);
      assertThat(orchestrator.getSummaryCoveredMessageId(5L)).isEqualTo(41L);
    } finally {
      s1InFlightRelease.countDown();
      s4OldRelease.countDown();
      asyncPool.shutdownNow();
    }
  }

  private static void waitUntil(java.util.function.BooleanSupplier condition)
      throws InterruptedException {
    long deadline = System.currentTimeMillis() + 5000L;
    while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) {
      Thread.sleep(10L);
    }
    assertThat(condition.getAsBoolean()).isTrue();
  }

  private static AiMessageEntity msg(Long id, String role, String content) {
    AiMessageEntity entity = new AiMessageEntity();
    entity.setId(id);
    entity.setRole(role);
    entity.setContent(content);
    return entity;
  }
}
