package com.slz.crm.server.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.slz.crm.platform.contract.ModelCallOptions;
import com.slz.crm.platform.contract.ModelProvider;
import com.slz.crm.platform.contract.TokenUsageRecorder;
import com.slz.crm.platform.contract.TokenUsageType;
import com.slz.crm.platform.mapper.PlatformTokenUsageMapper;
import com.slz.crm.platform.resilience.TurnExecutionDeadlineHolder;
import com.slz.crm.platform.token.PlatformTokenUsageEntity;
import com.slz.crm.platform.token.TokenBudgetProperties;
import com.slz.crm.platform.token.TokenBudgetRequest;
import com.slz.crm.platform.token.TokenBudgetScope;
import com.slz.crm.platform.token.TokenBudgetService;
import com.slz.crm.platform.token.TokenUsageRecorderImpl;
import com.slz.crm.pojo.ao.RoleAO;
import com.slz.crm.server.properties.AiProperties;
import com.slz.crm.server.service.AiMessageService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.function.FunctionToolCallback;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

/** R4 终态结算、单步快照累计、发送失败取消/释放、首结失败重试与已换下 emitter 续传顺序测试。 */
@ExtendWith({MockitoExtension.class, ReactorOnErrorDroppedExtension.class})
@DisplayName("R4 终态结算、用量快照累计与 emitter 失败续传")
class AiChatRuntimeSettlementBoundariesTest {

  private static final Pattern EVENT_ID = Pattern.compile("(?:^|\\n)id:\\s*([^\\r\\n]+)");

  @Test
  @DisplayName("当前连接 delta（含同帧 usage）、thinking、心跳、references 写失败时由终态认领者取消并按 generationId 结算或释放")
  void currentEmitterWriteFailures_cancelTurnAndSettleOrReleaseOnce() {
    // 1. delta 写失败且同一帧携带 usage → 不得丢该帧 usage，必须取消并入账一次
    Fixture f1 = new Fixture();
    FailingEmitter deltaFailEmitter = new FailingEmitter();
    AiStreamRegistry.ActiveStream s1 = f1.active(deltaFailEmitter, "gen-r4-delta", true, false);
    f1.reserve("gen-r4-delta", 42L, 500);
    TurnExecutionDeadlineHolder.DeadlineScope scope1 =
        new TurnExecutionDeadlineHolder.DeadlineScope(s1.getContext().budget().deadlineNanos());
    AtomicBoolean scope1Cancelled = new AtomicBoolean(false);
    scope1.registerCancelHook(() -> scope1Cancelled.set(true));
    s1.getContext().budget().registerScope(scope1);

    deltaFailEmitter.failNextSend();
    f1.chunkProcessor.handleChatChunk(
        s1,
        chunk("同帧内容", Map.of(), 12, 8, 20),
        new Usage[1],
        false,
        AiThinkTagStripper.streaming(),
        new AtomicBoolean(false));

    assertThat(s1.isFinished()).isTrue();
    assertThat(s1.getContext().budget().isCancelled()).isTrue();
    assertThat(scope1Cancelled.get()).isTrue();
    assertThat(f1.budgetService.inFlightTokens(TokenBudgetScope.USER, "user:42")).isZero();
    verify(f1.usageMapper, times(1)).insert(any(PlatformTokenUsageEntity.class));
    assertThat(f1.insertedEntities.get(0).getTotalTokens()).isEqualTo(20);
    f1.close();

    // 2. thinking 写失败且无 usage → 取消并释放预留
    Fixture f2 = new Fixture();
    FailingEmitter thinkFailEmitter = new FailingEmitter();
    AiStreamRegistry.ActiveStream s2 = f2.active(thinkFailEmitter, "gen-r4-think", true, false);
    f2.reserve("gen-r4-think", 42L, 500);
    thinkFailEmitter.failNextSend();
    f2.chunkProcessor.handleChatChunk(
        s2,
        chunk("", Map.of("reasoningContent", "思考片段"), 0, 0, 0),
        new Usage[1],
        true,
        AiThinkTagStripper.streaming(),
        new AtomicBoolean(false));

    assertThat(s2.isFinished()).isTrue();
    assertThat(s2.getContext().budget().isCancelled()).isTrue();
    assertThat(f2.budgetService.inFlightTokens(TokenBudgetScope.USER, "user:42")).isZero();
    verify(f2.usageMapper, never()).insert(any());
    f2.close();

    // 3. 心跳写失败且此前有 usage → 取消并按 generationId 入账一次
    Fixture f3 = new Fixture();
    FailingEmitter hbFailEmitter = new FailingEmitter();
    AiStreamRegistry.ActiveStream s3 = f3.active(hbFailEmitter, "gen-r4-hb", false, false);
    f3.reserve("gen-r4-hb", 42L, 500);
    f3.chunkProcessor.handleChatChunk(
        s3,
        chunk("部分", Map.of(), 30, 10, 40),
        new Usage[1],
        false,
        AiThinkTagStripper.streaming(),
        new AtomicBoolean(false));
    hbFailEmitter.failNextSend();
    f3.finalizer.sendHeartbeat(s3);

    assertThat(s3.isFinished()).isTrue();
    assertThat(s3.getContext().budget().isCancelled()).isTrue();
    assertThat(f3.budgetService.inFlightTokens(TokenBudgetScope.USER, "user:42")).isZero();
    verify(f3.usageMapper, times(1)).insert(any(PlatformTokenUsageEntity.class));
    assertThat(f3.insertedEntities.get(0).getTotalTokens()).isEqualTo(40);
    f3.close();

    // 4. 最终 references 写失败 → finishStreamNormally 认领终态后必须取消并结算/释放，且不落完整消息
    Fixture f4 = new Fixture();
    FailingEmitter refFailEmitter = new FailingEmitter();
    AiStreamRegistry.ActiveStream s4 = f4.active(refFailEmitter, "gen-r4-ref", false, true);
    f4.reserve("gen-r4-ref", 42L, 500);
    f4.chunkProcessor.handleChatChunk(
        s4,
        chunk("正文", Map.of(), 25, 15, 40),
        new Usage[1],
        false,
        AiThinkTagStripper.streaming(),
        new AtomicBoolean(false));
    refFailEmitter.failNextSend();
    f4.finalizer.finishStreamNormally(
        s4, s4.getContext(), "qwen-plus", new Usage[] {null}, new AtomicBoolean(false));

    assertThat(s4.isFinished()).isTrue();
    assertThat(s4.getContext().budget().isCancelled()).isTrue();
    assertThat(f4.budgetService.inFlightTokens(TokenBudgetScope.USER, "user:42")).isZero();
    verify(f4.store, never()).complete(any(), any(), any(), any());
    verify(f4.usageMapper, times(1)).insert(any(PlatformTokenUsageEntity.class));
    assertThat(f4.insertedEntities.get(0).getTotalTokens()).isEqualTo(40);
    f4.close();
  }

  @Test
  @DisplayName("按模型调用保存最近一份有效 usage 快照，在重试、换模或终态前纳入累计且重复快照只计一次")
  @SuppressWarnings("unchecked")
  void perModelCallLatestUsageSnapshot_accumulatesAcrossRetryAndFallbackWithoutDuplicateCounting()
      throws Exception {
    Fixture f = new Fixture();
    ModelProvider modelProvider = mock(ModelProvider.class);
    ObjectProvider<ModelProvider> mpProvider = mock(ObjectProvider.class);
    when(mpProvider.getIfAvailable()).thenReturn(modelProvider);
    ReflectionTestUtils.setField(f.lifecycle, "modelProviderProvider", mpProvider);

    Usage sharedDupUsage = usage(20, 10, 30);
    AtomicInteger attempt = new AtomicInteger(0);
    when(modelProvider.streamChat(any(Prompt.class), any(ModelCallOptions.class)))
        .thenAnswer(
            inv -> {
              int step = attempt.incrementAndGet();
              if (step == 1) {
                // 主模型第 1 次：先给 12，再更新为 18，随后零输出连接异常 → 触发重试前须纳入 18
                return Flux.concat(
                    Flux.just(chunk("", Map.of(), 10, 2, 12)),
                    Flux.just(chunk("", Map.of(), 10, 8, 18)),
                    Flux.error(new IOException("connection reset")));
              }
              if (step == 2) {
                // 重试：先报 20 后抛非连接错误 → 切备用模型前须纳入 20
                return Flux.concat(
                    Flux.just(chunk("", Map.of(), 15, 5, 20)),
                    Flux.error(new IllegalStateException("主模型不可用")));
              }
              // 备用模型：连续两帧携带同一重复快照 30，随后正常结束 → 30 只计一次
              return Flux.just(
                  chunk("备用", Map.of(), sharedDupUsage), chunk("回答", Map.of(), sharedDupUsage));
            });

    RecordingEmitter emitter = new RecordingEmitter();
    AiStreamRegistry.ActiveStream active = f.active(emitter, "gen-r4-accum", false, false);
    f.reserve("gen-r4-accum", 42L, 1000);
    when(f.store.complete(eq(70L), anyString(), anyString(), eq(68))).thenReturn(true);

    f.lifecycle.subscribe(active, active.getContext());
    long deadline = System.currentTimeMillis() + 3000L;
    while (!active.isCompleted() && System.currentTimeMillis() < deadline) {
      Thread.sleep(10L);
    }

    assertThat(active.isFinished()).isTrue();
    assertThat(active.isCompleted()).isTrue();
    assertThat(f.budgetService.inFlightTokens(TokenBudgetScope.USER, "user:42")).isZero();
    verify(f.usageMapper, times(1)).insert(any(PlatformTokenUsageEntity.class));
    // 18 + 20 + 30 = 68（步骤1不重复加12，步骤3重复快照30只计一次）
    assertThat(f.insertedEntities.get(0).getTotalTokens()).isEqualTo(68);
    f.close();
  }

  @Test
  @DisplayName("首次结算失败时，生产收尾路径重试同一份用量并在成功后释放预留")
  @SuppressWarnings("unchecked")
  void firstSettlementFailure_productionFinalizerRetriesSameUsageAndReleasesReservation() {
    Fixture f = new Fixture();
    AtomicInteger insertCalls = new AtomicInteger(0);
    when(f.usageMapper.insert(any(PlatformTokenUsageEntity.class)))
        .thenAnswer(
            inv -> {
              if (insertCalls.incrementAndGet() == 1) {
                throw new IllegalStateException("数据库瞬时失败");
              }
              f.insertedEntities.add(inv.getArgument(0));
              return 1;
            });

    ModelProvider modelProvider = mock(ModelProvider.class);
    ObjectProvider<ModelProvider> mpProvider = mock(ObjectProvider.class);
    when(mpProvider.getIfAvailable()).thenReturn(modelProvider);
    ReflectionTestUtils.setField(f.lifecycle, "modelProviderProvider", mpProvider);
    ChatResponse finalChunk = chunk("完成回答", Map.of(), 30, 20, 50);
    when(modelProvider.streamChat(any(Prompt.class), any(ModelCallOptions.class)))
        .thenReturn(Flux.just(finalChunk));

    RecordingEmitter emitter = new RecordingEmitter();
    AiStreamRegistry.ActiveStream active = f.active(emitter, "gen-r4-retry-settle", false, false);
    f.reserve("gen-r4-retry-settle", 42L, 500);
    when(f.store.complete(eq(70L), eq("完成回答"), anyString(), eq(50))).thenReturn(true);

    f.lifecycle.subscribe(active, active.getContext());

    assertThat(active.isFinished()).isTrue();
    assertThat(insertCalls.get()).isEqualTo(2);
    assertThat(f.insertedEntities).hasSize(1);
    assertThat(f.insertedEntities.get(0).getTotalTokens()).isEqualTo(50);
    assertThat(f.budgetService.inFlightTokens(TokenBudgetScope.USER, "user:42")).isZero();
    f.close();
  }

  @Test
  @DisplayName("已换下的 emitter 写失败后新连接仍可继续，缓冲帧按原顺序续传且终态仅结算一次")
  void retiredEmitterFailureAfterResume_continuesOnNewConnectionAndReplaysInOrder()
      throws Exception {
    PausingWriter writer = new PausingWriter();
    Fixture f = new Fixture(writer);
    FailingEmitter original = new FailingEmitter();
    RecordingEmitter replacement = new RecordingEmitter();
    AiStreamRegistry.ActiveStream active = f.active(original, "gen-r4-retired", false, true);
    f.reserve("gen-r4-retired", 42L, 500);

    assertThat(
            f.finalizer.sendBufferedEvent(
                active, "start", writer.toStartJson("7", 70L, "gen-r4-retired")))
        .isTrue();
    assertThat(f.finalizer.sendBufferedEvent(active, "delta", writer.toDeltaJson("第一段"))).isTrue();
    active.getPartialAnswer().append("第一段");

    original.failNextSend();
    FutureTask<Boolean> failedDelta =
        new FutureTask<>(
            () -> f.finalizer.sendBufferedEvent(active, "delta", writer.toDeltaJson("第二段")));
    Thread t = new Thread(failedDelta, "r4-retired-delta");
    t.setDaemon(true);
    t.start();
    assertThat(writer.failureReturned.await(5, TimeUnit.SECONDS)).isTrue();
    try {
      assertThat(writer.resume(active, replacement, "gen-r4-retired:1")).isTrue();
    } finally {
      writer.releaseFailure.countDown();
      assertThat(failedDelta.get(5, TimeUnit.SECONDS)).isTrue();
      t.join(5000);
    }

    assertThat(active.isFinished()).isFalse();
    assertThat(active.getEmitter()).isSameAs(replacement);
    assertThat(f.budgetService.inFlightTokens(TokenBudgetScope.USER, "user:42")).isEqualTo(500L);

    active.getPartialAnswer().append("第二段第三段");
    assertThat(f.finalizer.sendBufferedEvent(active, "delta", writer.toDeltaJson("第三段"))).isTrue();
    f.finalizer.finishStreamNormally(
        active,
        active.getContext(),
        "qwen-plus",
        new Usage[] {usage(20, 15, 35)},
        new AtomicBoolean(false));

    assertThat(active.isFinished()).isTrue();
    assertThat(replacement.isCompleted()).isTrue();
    assertThat(replacement.ids())
        .containsExactly(
            "gen-r4-retired:2",
            "gen-r4-retired:3",
            "gen-r4-retired:4",
            "gen-r4-retired:5",
            "gen-r4-retired:6");
    verify(f.usageMapper, times(1)).insert(any(PlatformTokenUsageEntity.class));
    assertThat(f.insertedEntities.get(0).getTotalTokens()).isEqualTo(35);
    assertThat(f.budgetService.inFlightTokens(TokenBudgetScope.USER, "user:42")).isZero();
    f.close();
  }

  @Test
  @DisplayName("并发回归（首步 18 token）：completeModelStep 提交步用量与当前 emitter 心跳写失败交错时不漏计且预留归零")
  @SuppressWarnings("unchecked")
  void singleStepCompleteModelStepVsHeartbeatWriteFailure_records18TokensOnceAndClearsInFlight()
      throws Exception {
    Fixture f = new Fixture();
    ModelProvider modelProvider = mock(ModelProvider.class);
    ObjectProvider<ModelProvider> mpProvider = mock(ObjectProvider.class);
    when(mpProvider.getIfAvailable()).thenReturn(modelProvider);
    ReflectionTestUtils.setField(f.lifecycle, "modelProviderProvider", mpProvider);

    AtomicBoolean pauseInCommit = new AtomicBoolean(false);
    CountDownLatch commitEnteredLatch = new CountDownLatch(1);
    CountDownLatch allowCommitProceedLatch = new CountDownLatch(1);
    AtomicReference<Thread> modelStepThread = new AtomicReference<>();
    Usage u18 = pausingUsage(10, 8, 18, pauseInCommit, commitEnteredLatch, allowCommitProceedLatch);

    when(modelProvider.streamChat(any(Prompt.class), any(ModelCallOptions.class)))
        .thenAnswer(
            inv ->
                Flux.just(chunk("首步回答", Map.of(), u18))
                    .doOnComplete(() -> pauseInCommit.set(true))
                    .subscribeOn(
                        Schedulers.fromExecutor(
                            command -> {
                              Thread t = new Thread(command, "r4-single-step-complete");
                              t.setDaemon(true);
                              modelStepThread.set(t);
                              t.start();
                            })));

    FailingEmitter emitter = new FailingEmitter();
    AiStreamRegistry.ActiveStream active = f.active(emitter, "gen-r4-race-18", false, false);
    f.reserve("gen-r4-race-18", 42L, 500);

    f.lifecycle.subscribe(active, active.getContext());
    assertThat(commitEnteredLatch.await(5, TimeUnit.SECONDS)).isTrue();

    CountDownLatch heartbeatFailedLatch = new CountDownLatch(1);
    emitter.failNextSend(heartbeatFailedLatch);
    Thread heartbeatThread =
        new Thread(() -> f.finalizer.sendHeartbeat(active), "r4-single-step-heartbeat-fail");
    heartbeatThread.setDaemon(true);
    heartbeatThread.start();

    assertThat(heartbeatFailedLatch.await(5, TimeUnit.SECONDS)).isTrue();
    awaitHeartbeatBlockedOnLedgerOrDone(heartbeatThread);
    allowCommitProceedLatch.countDown();

    heartbeatThread.join(5000);
    modelStepThread.get().join(5000);

    assertThat(heartbeatThread.isAlive()).isFalse();
    assertThat(modelStepThread.get().isAlive()).isFalse();
    assertThat(active.isFinished()).isTrue();
    assertThat(f.budgetService.inFlightTokens(TokenBudgetScope.USER, "user:42")).isZero();
    verify(f.usageMapper, times(1)).insert(any(PlatformTokenUsageEntity.class));
    assertThat(f.insertedEntities).hasSize(1);
    assertThat(f.insertedEntities.get(0).getTotalTokens()).isEqualTo(18);
    f.close();
  }

  @Test
  @DisplayName("并发回归（多步 11+18 token）：第 2 步 completeModelStep 与当前 emitter 心跳写失败交错时写入 29 token 且预留归零")
  @SuppressWarnings("unchecked")
  void multiStepCompleteModelStepVsHeartbeatWriteFailure_records29TokensOnceAndClearsInFlight()
      throws Exception {
    Fixture f = new Fixture();
    ModelProvider modelProvider = mock(ModelProvider.class);
    ObjectProvider<ModelProvider> mpProvider = mock(ObjectProvider.class);
    when(mpProvider.getIfAvailable()).thenReturn(modelProvider);
    ReflectionTestUtils.setField(f.lifecycle, "modelProviderProvider", mpProvider);

    AtomicBoolean pauseInCommit = new AtomicBoolean(false);
    CountDownLatch commitEnteredLatch = new CountDownLatch(1);
    CountDownLatch allowCommitProceedLatch = new CountDownLatch(1);
    AtomicReference<Thread> step1Thread = new AtomicReference<>();
    AtomicReference<Thread> step2Thread = new AtomicReference<>();
    Usage u11 = usage(6, 5, 11);
    Usage u18 = pausingUsage(10, 8, 18, pauseInCommit, commitEnteredLatch, allowCommitProceedLatch);

    AtomicInteger step = new AtomicInteger(0);
    when(modelProvider.streamChat(any(Prompt.class), any(ModelCallOptions.class)))
        .thenAnswer(
            inv -> {
              int currentStep = step.incrementAndGet();
              if (currentStep == 1) {
                return Flux.just(
                        toolChunk(
                            List.of(
                                new AssistantMessage.ToolCall(
                                    "call-1", "function", "echoTool", "{\"q\":\"hi\"}")),
                            u11))
                    .subscribeOn(
                        Schedulers.fromExecutor(
                            command -> {
                              Thread t = new Thread(command, "r4-multi-step-1");
                              t.setDaemon(true);
                              step1Thread.set(t);
                              t.start();
                            }));
              }
              return Flux.just(chunk("最终回答", Map.of(), u18))
                  .doOnComplete(() -> pauseInCommit.set(true))
                  .subscribeOn(
                      Schedulers.fromExecutor(
                          command -> {
                            Thread t = new Thread(command, "r4-multi-step-2");
                            t.setDaemon(true);
                            step2Thread.set(t);
                            t.start();
                          }));
            });

    ToolCallback echoTool =
        FunctionToolCallback.<Map<String, Object>, String>builder(
                "echoTool", args -> "{\"ok\":true}")
            .description("echoTool")
            .inputType(new ParameterizedTypeReference<Map<String, Object>>() {})
            .build();
    FailingEmitter emitter = new FailingEmitter();
    AiStreamRegistry.ActiveStream active =
        f.active(emitter, "gen-r4-race-29", false, false, List.of(echoTool));
    f.reserve("gen-r4-race-29", 42L, 500);

    f.lifecycle.subscribe(active, active.getContext());
    assertThat(commitEnteredLatch.await(5, TimeUnit.SECONDS)).isTrue();

    CountDownLatch heartbeatFailedLatch = new CountDownLatch(1);
    emitter.failNextSend(heartbeatFailedLatch);
    Thread heartbeatThread =
        new Thread(() -> f.finalizer.sendHeartbeat(active), "r4-multi-step-heartbeat-fail");
    heartbeatThread.setDaemon(true);
    heartbeatThread.start();

    assertThat(heartbeatFailedLatch.await(5, TimeUnit.SECONDS)).isTrue();
    awaitHeartbeatBlockedOnLedgerOrDone(heartbeatThread);
    allowCommitProceedLatch.countDown();

    heartbeatThread.join(5000);
    step2Thread.get().join(5000);
    step1Thread.get().join(5000);

    assertThat(heartbeatThread.isAlive()).isFalse();
    assertThat(step2Thread.get().isAlive()).isFalse();
    assertThat(step1Thread.get().isAlive()).isFalse();
    assertThat(active.isFinished()).isTrue();
    assertThat(f.budgetService.inFlightTokens(TokenBudgetScope.USER, "user:42")).isZero();
    verify(f.usageMapper, times(1)).insert(any(PlatformTokenUsageEntity.class));
    assertThat(f.insertedEntities).hasSize(1);
    assertThat(f.insertedEntities.get(0).getTotalTokens()).isEqualTo(29);
    f.close();
  }

  private static void awaitHeartbeatBlockedOnLedgerOrDone(Thread heartbeatThread) {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
    while (heartbeatThread.isAlive() && System.nanoTime() < deadline) {
      if (heartbeatThread.getState() == Thread.State.BLOCKED) {
        for (StackTraceElement frame : heartbeatThread.getStackTrace()) {
          if (frame.getClassName().contains("TurnExecutionUsageLedger")) {
            return;
          }
        }
      }
      Thread.onSpinWait();
    }
  }

  private static Usage pausingUsage(
      int prompt,
      int completion,
      int total,
      AtomicBoolean pauseInCommit,
      CountDownLatch enteredLatch,
      CountDownLatch allowProceedLatch) {
    return new Usage() {
      @Override
      public Integer getPromptTokens() {
        if (pauseInCommit.compareAndSet(true, false)) {
          enteredLatch.countDown();
          try {
            if (!allowProceedLatch.await(5, TimeUnit.SECONDS)) {
              throw new AssertionError("timed out waiting allowCommitProceedLatch");
            }
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
          }
        }
        return prompt;
      }

      @Override
      public Integer getCompletionTokens() {
        return completion;
      }

      @Override
      public Integer getTotalTokens() {
        return total;
      }

      @Override
      public Object getNativeUsage() {
        return null;
      }
    };
  }

  private static ChatResponse toolChunk(List<AssistantMessage.ToolCall> toolCalls, Usage usage) {
    ChatResponse response = mock(ChatResponse.class);
    Generation generation = mock(Generation.class);
    lenient().when(response.getResult()).thenReturn(generation);
    lenient()
        .when(generation.getOutput())
        .thenReturn(new AssistantMessage("", Map.of(), toolCalls));
    ChatResponseMetadata responseMetadata = mock(ChatResponseMetadata.class);
    lenient().when(response.getMetadata()).thenReturn(responseMetadata);
    lenient().when(responseMetadata.getUsage()).thenReturn(usage);
    return response;
  }

  private static ChatResponse chunk(
      String text, Map<String, Object> metadata, int prompt, int completion, int total) {
    return chunk(text, metadata, usage(prompt, completion, total));
  }

  private static ChatResponse chunk(String text, Map<String, Object> metadata, Usage usage) {
    ChatResponse response = mock(ChatResponse.class);
    Generation generation = mock(Generation.class);
    lenient().when(response.getResult()).thenReturn(generation);
    lenient().when(generation.getOutput()).thenReturn(new AssistantMessage(text, metadata));
    ChatResponseMetadata responseMetadata = mock(ChatResponseMetadata.class);
    lenient().when(response.getMetadata()).thenReturn(responseMetadata);
    lenient().when(responseMetadata.getUsage()).thenReturn(usage);
    return response;
  }

  private static Usage usage(int prompt, int completion, int total) {
    Usage u = mock(Usage.class);
    lenient().when(u.getPromptTokens()).thenReturn(prompt);
    lenient().when(u.getCompletionTokens()).thenReturn(completion);
    lenient().when(u.getTotalTokens()).thenReturn(total);
    return u;
  }

  private static final class Fixture {
    private final AiStreamRegistry registry = new AiStreamRegistry();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final AiAssistantMessageStore store = mock(AiAssistantMessageStore.class);
    private final PlatformTokenUsageMapper usageMapper = mock(PlatformTokenUsageMapper.class);
    private final List<PlatformTokenUsageEntity> insertedEntities = new CopyOnWriteArrayList<>();
    private final TokenBudgetService budgetService;
    private final AiChatSseEventWriter writer;
    private final AiChatStreamFinalizer finalizer;
    private final AiChatStreamChunkProcessor chunkProcessor;
    private final AiChatStreamLifecycle lifecycle;

    private Fixture() {
      this(new AiChatSseEventWriter());
    }

    @SuppressWarnings("unchecked")
    private Fixture(AiChatSseEventWriter writer) {
      this.writer = writer;
      lenient()
          .when(store.complete(any(Long.class), anyString(), anyString(), any(Integer.class)))
          .thenReturn(true);
      lenient()
          .when(usageMapper.insert(any(PlatformTokenUsageEntity.class)))
          .thenAnswer(
              inv -> {
                insertedEntities.add(inv.getArgument(0));
                return 1;
              });
      TokenBudgetProperties budgetProps = new TokenBudgetProperties();
      budgetProps.setEnabled(true);
      budgetProps.setDailyLimit(10_000L);
      budgetProps.setMonthlyLimit(100_000L);
      this.budgetService = new TokenBudgetService(usageMapper, budgetProps, meters);

      ObjectProvider<PlatformTokenUsageMapper> mapperProvider = mock(ObjectProvider.class);
      lenient().when(mapperProvider.getIfAvailable()).thenReturn(usageMapper);
      TokenUsageRecorder recorder = new TokenUsageRecorderImpl(mapperProvider, meters);
      ObjectProvider<TokenUsageRecorder> recorderProvider = mock(ObjectProvider.class);
      lenient().when(recorderProvider.getIfAvailable()).thenReturn(recorder);
      ObjectProvider<TokenBudgetService> budgetProvider = mock(ObjectProvider.class);
      lenient().when(budgetProvider.getIfAvailable()).thenReturn(budgetService);

      AiProperties aiProps = new AiProperties();
      aiProps.setHeartbeatEnabled(false);
      aiProps.setLlmTimeoutSeconds(60);
      aiProps.setTotalTimeoutSeconds(30);
      aiProps.setFallbackModel("qwen-turbo");
      aiProps.setConnectionRetryBaseDelayMillis(1L);

      AiChatMetrics metrics = new AiChatMetrics(meters, registry);
      AiChatPromptService promptService = mock(AiChatPromptService.class);
      lenient().when(promptService.getPromptVersion()).thenReturn("v1");
      lenient()
          .when(promptService.getPromptSource())
          .thenReturn(AiChatPromptService.PromptSource.FALLBACK);

      this.lifecycle =
          new AiChatStreamLifecycle(
              mock(ChatClient.Builder.class),
              aiProps,
              mock(AiMessageService.class),
              registry,
              promptService,
              writer,
              new AiChatStreamHeartbeat(aiProps, mock(ScheduledExecutorService.class)),
              metrics,
              store,
              "qwen-plus");
      ReflectionTestUtils.setField(lifecycle, "tokenUsageRecorderProvider", recorderProvider);
      ReflectionTestUtils.setField(lifecycle, "tokenBudgetServiceProvider", budgetProvider);
      this.finalizer = (AiChatStreamFinalizer) ReflectionTestUtils.getField(lifecycle, "finalizer");
      this.chunkProcessor =
          (AiChatStreamChunkProcessor) ReflectionTestUtils.getField(lifecycle, "chunkProcessor");
    }

    private AiStreamRegistry.ActiveStream active(
        RecordingEmitter emitter, String generationId, boolean thinking, boolean withReferences) {
      return active(emitter, generationId, thinking, withReferences, List.of());
    }

    private AiStreamRegistry.ActiveStream active(
        RecordingEmitter emitter,
        String generationId,
        boolean thinking,
        boolean withReferences,
        List<ToolCallback> toolCallbacks) {
      AiStreamRegistry.ActiveStream active =
          new AiStreamRegistry.ActiveStream(7L, emitter, generationId);
      active.setAssistantMessageId(70L);
      AiReferenceCollector collector =
          withReferences
              ? new AiReferenceCollector() {
                @Override
                public List<Reference> getReferences() {
                  return List.of(new Reference("customer", 99L, "参考客户"));
                }
              }
              : new AiReferenceCollector();
      RoleAO user = new RoleAO();
      user.setId(42L);
      user.setRoleId(3L);
      TurnExecutionBudget budget = TurnExecutionBudget.create(generationId, 30L, 14, 10, 1);
      active.setContext(
          new AiChatStreamContext(
              7L,
              emitter,
              new ArrayList<>(List.of(new UserMessage("测试"))),
              toolCallbacks,
              null,
              false,
              thinking,
              0,
              System.currentTimeMillis(),
              new AtomicInteger(0),
              collector,
              user,
              budget));
      active.setSubscription(mock(Disposable.class));
      registry.register(7L, active);
      return active;
    }

    private void reserve(String generationId, long userId, long estimated) {
      assertThat(
              budgetService
                  .reserve(
                      generationId,
                      new TokenBudgetRequest(
                          TokenBudgetScope.USER, "user:" + userId, TokenUsageType.CHAT, estimated))
                  .allowed())
          .isTrue();
    }

    private void close() {
      meters.close();
    }
  }

  private static class RecordingEmitter extends SseEmitter {
    final List<String> frames = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final AtomicBoolean completed = new AtomicBoolean();

    @Override
    public void send(SseEventBuilder event) throws IOException {
      if (completed.get()) {
        throw new IllegalStateException("ResponseBodyEmitter has already completed");
      }
      frames.add(render(event));
    }

    @Override
    public void complete() {
      completed.set(true);
      super.complete();
    }

    boolean isCompleted() {
      return completed.get();
    }

    List<String> ids() {
      return frames.stream()
          .map(RecordingEmitter::eventId)
          .filter(java.util.Objects::nonNull)
          .toList();
    }

    private static String render(SseEventBuilder event) {
      return event.build().stream()
          .map(part -> String.valueOf(part.getData()))
          .collect(Collectors.joining());
    }

    private static String eventId(String frame) {
      Matcher matcher = EVENT_ID.matcher(frame);
      return matcher.find() ? matcher.group(1).trim() : null;
    }
  }

  private static final class FailingEmitter extends RecordingEmitter {
    private final AtomicInteger failNextSends = new AtomicInteger();
    private final AtomicReference<CountDownLatch> onFailureLatch = new AtomicReference<>();

    void failNextSend() {
      failNextSend(null);
    }

    void failNextSend(CountDownLatch onFailure) {
      onFailureLatch.set(onFailure);
      failNextSends.incrementAndGet();
    }

    @Override
    public void send(SseEventBuilder event) throws IOException {
      if (failNextSends.getAndUpdate(v -> Math.max(0, v - 1)) > 0) {
        CountDownLatch latch = onFailureLatch.getAndSet(null);
        if (latch != null) {
          latch.countDown();
        }
        throw new IOException("test: emitter send failed");
      }
      super.send(event);
    }
  }

  private static final class PausingWriter extends AiChatSseEventWriter {
    private final CountDownLatch failureReturned = new CountDownLatch(1);
    private final CountDownLatch releaseFailure = new CountDownLatch(1);

    @Override
    public boolean sendBufferedEvent(
        AiStreamRegistry.ActiveStream activeStream, String event, String data) {
      boolean sent = super.sendBufferedEvent(activeStream, event, data);
      if (!sent) {
        failureReturned.countDown();
        try {
          if (!releaseFailure.await(5, TimeUnit.SECONDS)) {
            throw new AssertionError("test did not release failed send");
          }
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw new AssertionError(interrupted);
        }
      }
      return sent;
    }
  }
}
