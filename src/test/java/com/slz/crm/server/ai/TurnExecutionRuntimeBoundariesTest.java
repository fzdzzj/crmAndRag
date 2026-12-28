package com.slz.crm.server.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.slz.crm.common.untils.BaseUnit;
import com.slz.crm.platform.contract.ModelCallOptions;
import com.slz.crm.platform.contract.ModelProvider;
import com.slz.crm.platform.contract.TokenUsageRecord;
import com.slz.crm.platform.contract.TokenUsageRecorder;
import com.slz.crm.platform.resilience.TurnExecutionDeadlineHolder;
import com.slz.crm.pojo.ao.RoleAO;
import com.slz.crm.pojo.dto.ai.AiDraftResult;
import com.slz.crm.server.config.TurnDeadlineStatementInterceptor;
import com.slz.crm.server.mapper.AiToolCallLogMapper;
import com.slz.crm.server.properties.AiProperties;
import com.slz.crm.server.service.AiMessageService;
import com.slz.crm.server.service.PendingActionService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.plugin.Invocation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.function.FunctionToolCallback;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.publisher.Flux;

/** 单轮执行上限、批量工具原子配额、重复读纠偏、慢工具取消、预算共享与同生成草稿幂等回归测试。 */
@ExtendWith({MockitoExtension.class, ReactorOnErrorDroppedExtension.class})
@DisplayName("CRM Agent 单轮运行时边界与草稿幂等")
class TurnExecutionRuntimeBoundariesTest {

  @Mock private ChatClient.Builder chatClientBuilder;
  @Mock private AiMessageService aiMessageService;
  @Mock private AiAssistantMessageStore assistantMessageStore;
  @Mock private ModelProvider modelProvider;
  @Mock private TokenUsageRecorder tokenUsageRecorder;
  @Mock private ObjectProvider<ModelProvider> modelProviderProvider;
  @Mock private ObjectProvider<TokenUsageRecorder> tokenUsageRecorderProvider;

  private AiProperties aiProperties;
  private AiStreamRegistry registry;
  private AiChatSseEventWriter eventWriter;
  private AiChatStreamLifecycle lifecycle;

  @BeforeEach
  void setUp() {
    aiProperties = new AiProperties();
    aiProperties.setHeartbeatEnabled(false);
    aiProperties.setLlmTimeoutSeconds(60);
    aiProperties.setTotalTimeoutSeconds(30);
    aiProperties.setMaxModelCalls(14);
    aiProperties.setMaxToolCalls(10);
    aiProperties.setDuplicateReadMaxCorrections(1);
    aiProperties.setFallbackModel("qwen-turbo");
    aiProperties.setConnectionRetryBaseDelayMillis(1L);

    registry = new AiStreamRegistry();
    eventWriter = spy(new AiChatSseEventWriter());
    AiChatPromptService promptService = new AiChatPromptService();
    AiChatMetrics metrics = new AiChatMetrics(new SimpleMeterRegistry(), registry);
    AiChatStreamHeartbeat heartbeat =
        new AiChatStreamHeartbeat(aiProperties, mock(ScheduledExecutorService.class));
    lifecycle =
        new AiChatStreamLifecycle(
            chatClientBuilder,
            aiProperties,
            aiMessageService,
            registry,
            promptService,
            eventWriter,
            heartbeat,
            metrics,
            assistantMessageStore,
            "qwen-plus");
    lenient().when(modelProviderProvider.getIfAvailable()).thenReturn(modelProvider);
    lenient().when(tokenUsageRecorderProvider.getIfAvailable()).thenReturn(tokenUsageRecorder);
    ReflectionTestUtils.setField(lifecycle, "modelProviderProvider", modelProviderProvider);
    ReflectionTestUtils.setField(
        lifecycle, "tokenUsageRecorderProvider", tokenUsageRecorderProvider);
  }

  @AfterEach
  void tearDown() {
    BaseUnit.removeCurrentId();
  }

  @Test
  @DisplayName("持续调工具触顶后切换无工具综合收尾并重放终态")
  void continuousToolCalls_hitMaxToolCalls_synthesizesOnceAndSupportsResume() throws Exception {
    AtomicInteger toolExecCount = new AtomicInteger(0);
    ToolCallback queryTool =
        buildTool(
            "queryContract",
            args -> {
              int n = toolExecCount.incrementAndGet();
              return "{\"contract\":\"HT-" + n + "\"}";
            });

    AtomicInteger modelCalls = new AtomicInteger(0);
    when(modelProvider.streamChat(any(Prompt.class), any(ModelCallOptions.class)))
        .thenAnswer(
            inv -> {
              int step = modelCalls.incrementAndGet();
              ModelCallOptions opts = inv.getArgument(1);
              if (step <= 3 && opts.hasTools()) {
                return Flux.just(
                    toolCallResponse(
                        List.of(
                            new AssistantMessage.ToolCall(
                                "call-" + step,
                                "function",
                                "queryContract",
                                "{\"pageNum\":" + step + "}")),
                        10,
                        5,
                        15));
              }
              assertThat(opts.hasTools()).isFalse();
              return Flux.just(textResponse("基于已查到的 HT-1 和 HT-2 汇总回答。", 20, 10, 30));
            });

    RecordingSseEmitter emitter = new RecordingSseEmitter();
    TurnExecutionBudget budget = TurnExecutionBudget.create("gen-loop-1", 30, 6, 2, 1);
    AiStreamRegistry.ActiveStream active =
        new AiStreamRegistry.ActiveStream(9L, emitter, "gen-loop-1");
    active.setAssistantMessageId(88L);
    active.setContext(
        AiChatStreamContext.initial(
            9L,
            emitter,
            new ArrayList<>(List.of(new UserMessage("查全部合同"))),
            List.of(queryTool),
            System.currentTimeMillis(),
            buildUser(42L),
            false,
            budget));
    registry.register(9L, active);
    when(assistantMessageStore.complete(eq(88L), anyString(), anyString(), eq(60)))
        .thenReturn(true);

    lifecycle.subscribe(active, active.getContext());

    assertThat(active.isFinished()).isTrue();
    assertThat(toolExecCount.get()).isEqualTo(2);
    assertThat(modelCalls.get()).isEqualTo(4);
    assertThat(active.getPartialAnswer().toString()).contains("HT-1").contains("HT-2");

    // 多步调用 usage 准确累加：15 + 15 + 15 + 30 = 75? Wait: step1(15)+step2(15)+step3(15)+step4(30)
    // step1:15 (tool 1), step2:15 (tool 2), step3:15 (tool 3 rejected at budget=2), step4:30
    // (synthesis)
    ArgumentCaptor<TokenUsageRecord> usageCaptor = ArgumentCaptor.forClass(TokenUsageRecord.class);
    verify(tokenUsageRecorder, times(1)).record(usageCaptor.capture());
    assertThat(usageCaptor.getValue().totalTokens()).isEqualTo(75L);

    // Last-Event-ID 续传可重放终态（不重跑模型）
    RecordingSseEmitter resumeEmitter = new RecordingSseEmitter();
    assertThat(eventWriter.resume(active, resumeEmitter, "gen-loop-1:0")).isTrue();
    assertThat(resumeEmitter.frames.stream().anyMatch(f -> f.contains("event:done"))).isTrue();
    assertThat(modelCalls.get()).isEqualTo(4);
  }

  @Test
  @DisplayName("单响应批量申请 5 个工具且剩余额度 3 时原子截断派发")
  void batchToolCalls_exceedRemainingQuota_atomicallyDispatchesOnlyRemaining() {
    AtomicInteger executed = new AtomicInteger(0);
    ToolCallback queryTool =
        buildTool(
            "queryContract",
            args -> {
              executed.incrementAndGet();
              return "{\"ok\":true}";
            });
    List<AssistantMessage.ToolCall> batch = new ArrayList<>();
    for (int i = 1; i <= 5; i++) {
      batch.add(
          new AssistantMessage.ToolCall(
              "batch-" + i, "function", "queryContract", "{\"pageNum\":" + i + "}"));
    }

    AtomicInteger modelCalls = new AtomicInteger(0);
    when(modelProvider.streamChat(any(Prompt.class), any(ModelCallOptions.class)))
        .thenAnswer(
            inv -> {
              int step = modelCalls.incrementAndGet();
              if (step == 1) {
                return Flux.just(toolCallResponse(batch, 10, 5, 15));
              }
              return Flux.just(textResponse("批量检索已完成 3 项。", 10, 5, 15));
            });

    RecordingSseEmitter emitter = new RecordingSseEmitter();
    TurnExecutionBudget budget = TurnExecutionBudget.create("gen-batch", 30, 5, 3, 1);
    AiStreamRegistry.ActiveStream active =
        new AiStreamRegistry.ActiveStream(9L, emitter, "gen-batch");
    active.setAssistantMessageId(89L);
    active.setContext(
        AiChatStreamContext.initial(
            9L,
            emitter,
            new ArrayList<>(List.of(new UserMessage("批量查"))),
            List.of(queryTool),
            System.currentTimeMillis(),
            buildUser(42L),
            false,
            budget));
    registry.register(9L, active);
    when(assistantMessageStore.complete(eq(89L), anyString(), anyString(), eq(30)))
        .thenReturn(true);

    lifecycle.subscribe(active, active.getContext());

    assertThat(active.isFinished()).isTrue();
    assertThat(executed.get()).isEqualTo(3);
    assertThat(budget.toolCallsUsed()).isEqualTo(3);
    assertThat(budget.remainingToolCalls()).isZero();
    assertThat(budget.isToolDispatchStopped()).isTrue();
  }

  @Test
  @DisplayName("连续无进展重复读调用按规范化参数识别，允许 1 次有界纠偏，仍重复则停止派发")
  void duplicateReadCalls_correctsOnceThenStopsDispatch_whileMaxFixRoundsRemainsForArgErrors() {
    AtomicInteger queryExecutions = new AtomicInteger(0);
    ToolCallback queryTool =
        buildTool(
            "queryContract",
            args -> {
              queryExecutions.incrementAndGet();
              return "{\"items\":[\"A\"]}";
            });

    AtomicInteger modelCalls = new AtomicInteger(0);
    when(modelProvider.streamChat(any(Prompt.class), any(ModelCallOptions.class)))
        .thenAnswer(
            inv -> {
              int step = modelCalls.incrementAndGet();
              if (step == 1) {
                return Flux.just(
                    toolCallResponse(
                        List.of(
                            new AssistantMessage.ToolCall(
                                "c1", "function", "queryContract", "{\"a\":1,\"b\":2}")),
                        5,
                        5,
                        10));
              }
              if (step == 2) {
                // 参数键序不同但规范化后等价 → 第 1 次重复读：应触发有界纠偏而非再次打工具
                return Flux.just(
                    toolCallResponse(
                        List.of(
                            new AssistantMessage.ToolCall(
                                "c2", "function", "queryContract", "{ \"b\" : 2 , \"a\" : 1 }")),
                        5,
                        5,
                        10));
              }
              if (step == 3) {
                // 纠偏后仍重复 → 停止派发工具并转为无工具收尾
                return Flux.just(
                    toolCallResponse(
                        List.of(
                            new AssistantMessage.ToolCall(
                                "c3", "function", "queryContract", "{\"a\":1,\"b\":2}")),
                        5,
                        5,
                        10));
              }
              return Flux.just(textResponse("停止重复查询并直接回答。", 5, 5, 10));
            });

    RecordingSseEmitter emitter = new RecordingSseEmitter();
    TurnExecutionBudget budget = TurnExecutionBudget.create("gen-dup", 30, 8, 10, 1);
    AiStreamRegistry.ActiveStream active =
        new AiStreamRegistry.ActiveStream(9L, emitter, "gen-dup");
    active.setAssistantMessageId(90L);
    active.setContext(
        AiChatStreamContext.initial(
            9L,
            emitter,
            new ArrayList<>(List.of(new UserMessage("查合同"))),
            List.of(queryTool),
            System.currentTimeMillis(),
            buildUser(42L),
            false,
            budget));
    registry.register(9L, active);
    when(assistantMessageStore.complete(eq(90L), anyString(), anyString(), eq(40)))
        .thenReturn(true);

    lifecycle.subscribe(active, active.getContext());

    assertThat(active.isFinished()).isTrue();
    assertThat(queryExecutions.get()).isEqualTo(1);
    assertThat(budget.stopReason()).isEqualTo(TurnExecutionBudget.REASON_DUPLICATE_TOOL_LOOP);

    // 验证 max-fix-rounds 对参数异常仍保留修参提示语义
    AiToolCallbackFactory factory = new AiToolCallbackFactory();
    ReflectionTestUtils.setField(factory, "aiProperties", aiProperties);
    ReflectionTestUtils.setField(factory, "aiToolCallLogMapper", mock(AiToolCallLogMapper.class));
    ReflectionTestUtils.setField(
        factory, "aiAuditExecutor", (java.util.concurrent.Executor) Runnable::run);
    ReflectionTestUtils.setField(
        factory, "metrics", new AiChatMetrics(new SimpleMeterRegistry(), registry));
    ToolCallback repairable =
        factory.build(
            "queryTaskComment",
            "desc",
            "{}",
            null,
            (args, tc) -> {
              throw new IllegalArgumentException("taskId 不能为空");
            },
            buildUser(42L));
    ToolContext tc =
        new ToolContext(Map.of("repairCounter", new java.util.concurrent.atomic.AtomicInteger(0)));
    String r1 = repairable.call("{}", tc);
    String r2 = repairable.call("{}", tc);
    String r3 = repairable.call("{}", tc);
    assertThat(r1).contains("请根据错误信息修正参数后重试");
    assertThat(r2).contains("请根据错误信息修正参数后重试");
    assertThat(r3).contains("不要继续重试");
  }

  @Test
  @DisplayName("慢工具消费同一总截止时间：超时中断执行线程、下传 JDBC 超时并触发 Statement.cancel")
  void slowToolTimeout_interruptsThreadAndCancelsJdbcStatement() throws Throwable {
    // 1. 验证 JDBC Statement 超时下传与取消钩子实际收尾
    TurnDeadlineStatementInterceptor interceptor = new TurnDeadlineStatementInterceptor();
    StatementHandler handler = mock(StatementHandler.class);
    Statement statement = mock(Statement.class);
    when(statement.getQueryTimeout()).thenReturn(0);
    when(statement.isClosed()).thenReturn(false);

    long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1500);
    TurnExecutionDeadlineHolder.DeadlineScope prev = TurnExecutionDeadlineHolder.enter(deadline);
    try {
      Invocation prepareInv =
          new Invocation(
              handler,
              StatementHandler.class.getMethod("prepare", Connection.class, Integer.class),
              new Object[] {null, null}) {
            @Override
            public Object proceed() {
              return statement;
            }
          };
      interceptor.intercept(prepareInv);
      verify(statement).setQueryTimeout(2);
      TurnExecutionDeadlineHolder.current().cancel();
      verify(statement).cancel();
    } finally {
      TurnExecutionDeadlineHolder.exit(prev);
    }

    // 2. 验证 AiToolCallCoordinator 在超总截止时中断慢工具并只收尾一次
    AtomicBoolean interruptedObserved = new AtomicBoolean(false);
    CountDownLatch started = new CountDownLatch(1);
    ToolCallback slowTool =
        buildTool(
            "slowQuery",
            args -> {
              started.countDown();
              try {
                Thread.sleep(5000);
              } catch (InterruptedException e) {
                interruptedObserved.set(true);
                Thread.currentThread().interrupt();
              }
              return "{\"slow\":true}";
            });

    ChatResponse slowCallResp =
        toolCallResponse(
            List.of(new AssistantMessage.ToolCall("c1", "function", "slowQuery", "{}")), 5, 5, 10);
    when(modelProvider.streamChat(any(Prompt.class), any(ModelCallOptions.class)))
        .thenReturn(Flux.just(slowCallResp));

    RecordingSseEmitter emitter = new RecordingSseEmitter();
    TurnExecutionBudget budget = TurnExecutionBudget.withMillis("gen-slow", 120L, 5, 5, 1);
    AiStreamRegistry.ActiveStream active =
        new AiStreamRegistry.ActiveStream(9L, emitter, "gen-slow");
    active.setAssistantMessageId(91L);
    active.setContext(
        AiChatStreamContext.initial(
            9L,
            emitter,
            new ArrayList<>(List.of(new UserMessage("慢工具测试"))),
            List.of(slowTool),
            System.currentTimeMillis(),
            buildUser(42L),
            false,
            budget));
    registry.register(9L, active);
    when(assistantMessageStore.complete(eq(91L), anyString(), anyString(), eq(10)))
        .thenReturn(true);

    lifecycle.subscribe(active, active.getContext());

    assertThat(started.await(1, TimeUnit.SECONDS)).isTrue();
    // 等待慢工具线程感知 interrupt
    long deadlineWait = System.currentTimeMillis() + 1000;
    while (!interruptedObserved.get() && System.currentTimeMillis() < deadlineWait) {
      Thread.sleep(10);
    }
    assertThat(interruptedObserved.get()).isTrue();
    assertThat(active.isFinished()).isTrue();
    assertThat(budget.stopReason()).isEqualTo(TurnExecutionBudget.REASON_TOTAL_TIMEOUT);
    assertThat(emitter.frames.stream().filter(f -> f.contains("event:done")).count()).isEqualTo(1L);
  }

  @Test
  @DisplayName("预算触顶时备用模型同样受限，不越界发起备用模型调用")
  void modelBudgetExhausted_blocksFallbackModelAndFinalizesOnce() {
    when(modelProvider.streamChat(any(Prompt.class), any(ModelCallOptions.class)))
        .thenReturn(Flux.error(new IllegalStateException("主模型失败")));

    RecordingSseEmitter emitter = new RecordingSseEmitter();
    // maxModelCalls=1：主模型用掉唯一 1 次后失败，备用模型必须被同一预算拦截
    TurnExecutionBudget budget = TurnExecutionBudget.create("gen-cap", 30, 1, 5, 1);
    AiStreamRegistry.ActiveStream active =
        new AiStreamRegistry.ActiveStream(9L, emitter, "gen-cap");
    active.setAssistantMessageId(92L);
    active.setContext(
        AiChatStreamContext.initial(
            9L,
            emitter,
            new ArrayList<>(List.of(new UserMessage("测试备用受限"))),
            List.of(),
            System.currentTimeMillis(),
            buildUser(42L),
            false,
            budget));
    registry.register(9L, active);
    when(assistantMessageStore.complete(eq(92L), anyString(), eq("{\"fallback\":true}"), eq(0)))
        .thenReturn(true);

    lifecycle.subscribe(active, active.getContext());

    assertThat(active.isFinished()).isTrue();
    assertThat(budget.modelCallsUsed()).isEqualTo(1);
    verify(modelProvider, times(1)).streamChat(any(Prompt.class), any(ModelCallOptions.class));
    assertThat(emitter.frames.stream().filter(f -> f.contains("event:done")).count()).isEqualTo(1L);
  }

  @Test
  @DisplayName("同生成内草稿已提交但正文未输出、连接失败重试时复用原 pendingId；不同参数或新一轮正常起草")
  void sameGenerationDraftIdempotency_reusesPendingIdOnRetry_andAllowsDifferentArgsOrNewTurn()
      throws Exception {
    PendingActionService pendingActionService = mock(PendingActionService.class);
    AiDraftToolExecutors draftExecutors = new AiDraftToolExecutors(pendingActionService);

    AtomicInteger submitCalls = new AtomicInteger(0);
    when(pendingActionService.submitDraft(eq(9L), eq(42L), eq("CREATE_ORDER"), anyString()))
        .thenAnswer(
            inv -> {
              int n = submitCalls.incrementAndGet();
              return AiDraftResult.builder()
                  .pendingId("PA202612270000" + n)
                  .status("DRAFTING")
                  .missingFields(List.of("productName"))
                  .build();
            });
    AtomicInteger mergeCalls = new AtomicInteger(0);
    when(pendingActionService.mergeDraft(
            eq("PA2026122700001"), eq(42L), eq(9L), eq("CREATE_ORDER"), anyString()))
        .thenAnswer(
            inv -> {
              mergeCalls.incrementAndGet();
              return AiDraftResult.builder().pendingId("PA2026122700001").status("PENDING").build();
            });

    ToolCallback draftTool =
        FunctionToolCallback.<Map<String, Object>, Object>builder(
                "createOrderDraft",
                (args, tc) -> {
                  try {
                    return draftExecutors.executeCreateOrderDraft(args, tc);
                  } catch (Exception e) {
                    throw new RuntimeException(e);
                  }
                })
            .description("draft")
            .inputType(new ParameterizedTypeReference<Map<String, Object>>() {})
            .build();

    BaseUnit.setCurrentRole(buildUser(42L));
    AtomicInteger modelAttempts = new AtomicInteger(0);
    when(modelProvider.streamChat(any(Prompt.class), any(ModelCallOptions.class)))
        .thenAnswer(
            inv -> {
              int step = modelAttempts.incrementAndGet();
              if (step == 1) {
                return Flux.just(
                    toolCallResponse(
                        List.of(
                            new AssistantMessage.ToolCall(
                                "d1",
                                "function",
                                "createOrderDraft",
                                "{\"contractId\":5,\"amount\":100}")),
                        5,
                        5,
                        10));
              }
              if (step == 2) {
                // 草稿已提交、正文尚未输出，模型连接失败触发重试
                return Flux.error(new IOException("connection reset"));
              }
              if (step == 3) {
                // 同生成重试再次提交同逻辑参数（键序不同）→ 必须复用 PA2026122700001
                return Flux.just(
                    toolCallResponse(
                        List.of(
                            new AssistantMessage.ToolCall(
                                "d2",
                                "function",
                                "createOrderDraft",
                                "{\"amount\":100,\"contractId\":5}")),
                        5,
                        5,
                        10));
              }
              if (step == 4) {
                // 同生成内不同参数 → 允许正常再起草
                return Flux.just(
                    toolCallResponse(
                        List.of(
                            new AssistantMessage.ToolCall(
                                "d3",
                                "function",
                                "createOrderDraft",
                                "{\"contractId\":6,\"amount\":200}")),
                        5,
                        5,
                        10));
              }
              return Flux.just(textResponse("草稿已生成，请确认。", 5, 5, 10));
            });

    RecordingSseEmitter emitter = new RecordingSseEmitter();
    TurnExecutionBudget budget1 = TurnExecutionBudget.create("gen-draft-1", 30, 10, 10, 1);
    AiStreamRegistry.ActiveStream active1 =
        new AiStreamRegistry.ActiveStream(9L, emitter, "gen-draft-1");
    active1.setAssistantMessageId(93L);
    active1.setContext(
        AiChatStreamContext.initial(
            9L,
            emitter,
            new ArrayList<>(List.of(new UserMessage("帮我起草订单"))),
            List.of(draftTool),
            System.currentTimeMillis(),
            buildUser(42L),
            false,
            budget1));
    registry.register(9L, active1);
    when(assistantMessageStore.complete(eq(93L), anyString(), anyString(), eq(40)))
        .thenReturn(true);

    lifecycle.subscribe(active1, active1.getContext());

    long waitEnd = System.currentTimeMillis() + 2000;
    while (!active1.isFinished() && System.currentTimeMillis() < waitEnd) {
      Thread.sleep(10);
    }
    assertThat(active1.isFinished()).isTrue();
    // 第1次生成只调用了 2 次 submitDraft（同参数重试被幂等复用，不同参数正常新建）
    assertThat(submitCalls.get()).isEqualTo(2);

    // 验证同生成内 mergeDraft 重复提交同样幂等复用
    ToolContext gen1Tc = new ToolContext(Map.of("sessionId", 9L, "budget", budget1));
    AiDraftResult m1 =
        (AiDraftResult)
            draftExecutors.executeCreateOrderDraft(
                Map.of("pendingId", "PA2026122700001", "productName", "产品A"), gen1Tc);
    AiDraftResult m2 =
        (AiDraftResult)
            draftExecutors.executeCreateOrderDraft(
                Map.of("productName", "产品A", "pendingId", "PA2026122700001"), gen1Tc);
    assertThat(m1.getPendingId()).isEqualTo("PA2026122700001");
    assertThat(m2.getPendingId()).isEqualTo("PA2026122700001");
    assertThat(mergeCalls.get()).isEqualTo(1);

    // 新一轮明确发起的同参数起草（新 generationId）可正常新起草
    TurnExecutionBudget budget2 = TurnExecutionBudget.create("gen-draft-2", 30, 10, 10, 1);
    ToolContext gen2Tc = new ToolContext(Map.of("sessionId", 9L, "budget", budget2));
    AiDraftResult nextTurn =
        (AiDraftResult)
            draftExecutors.executeCreateOrderDraft(Map.of("contractId", 5, "amount", 100), gen2Tc);
    assertThat(nextTurn.getPendingId()).isEqualTo("PA2026122700003");
    assertThat(submitCalls.get()).isEqualTo(3);
  }

  @Test
  @DisplayName("R1超时：从实际工具派发入口触发协调器超时时立即调用工具线程登记的 Statement.cancel")
  void coordinatorTimeout_fromRealToolDispatchEntry_immediatelyCancelsRegisteredJdbcStatement()
      throws Exception {
    TurnDeadlineStatementInterceptor interceptor = new TurnDeadlineStatementInterceptor();
    StatementHandler handler = mock(StatementHandler.class);
    Statement blockingStmt = mock(Statement.class);
    CountDownLatch statementCancelCalled = new CountDownLatch(1);
    AtomicBoolean closed = new AtomicBoolean(false);
    when(blockingStmt.getQueryTimeout()).thenReturn(0);
    when(blockingStmt.isClosed()).thenAnswer(inv -> closed.get());
    org.mockito.Mockito.doAnswer(
            inv -> {
              statementCancelCalled.countDown();
              return null;
            })
        .when(blockingStmt)
        .cancel();

    ToolCallback jdbcSlowTool =
        buildTool(
            "slowSqlQuery",
            args -> {
              try {
                Invocation prepareInv =
                    new Invocation(
                        handler,
                        StatementHandler.class.getMethod(
                            "prepare", Connection.class, Integer.class),
                        new Object[] {null, null}) {
                      @Override
                      public Object proceed() {
                        return blockingStmt;
                      }
                    };
                Statement stmt = (Statement) interceptor.intercept(prepareInv);
                Invocation queryInv =
                    new Invocation(
                        handler,
                        StatementHandler.class.getMethod(
                            "query",
                            Statement.class,
                            org.apache.ibatis.session.ResultHandler.class),
                        new Object[] {stmt, null}) {
                      @Override
                      public Object proceed() {
                        try {
                          // 等待 Statement.cancel() 被立即调用后再退出，模拟真实阻塞 JDBC 查询
                          statementCancelCalled.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException interrupted) {
                          Thread.currentThread().interrupt();
                        }
                        return List.of();
                      }
                    };
                interceptor.intercept(queryInv);
              } catch (Throwable t) {
                throw new RuntimeException(t);
              }
              return "{\"done\":true}";
            });

    // 1. 直接验证 AiToolCallCoordinator.executeBatch 超时后立即触发 Statement.cancel（尚未调用
    // budget.cancelAllActive）
    AiToolCallCoordinator coordinator = new AiToolCallCoordinator();
    TurnExecutionBudget directBudget =
        TurnExecutionBudget.withMillis("gen-coord-cancel", 80L, 5, 5, 1);
    AiToolCallCoordinator.BatchExecutionResult batchResult =
        coordinator.executeBatch(
            List.of(new AssistantMessage.ToolCall("tc-1", "function", "slowSqlQuery", "{}")),
            List.of(jdbcSlowTool),
            Map.of(),
            directBudget,
            buildUser(42L));
    assertThat(batchResult.deadlineExpired()).isTrue();
    assertThat(statementCancelCalled.await(500, TimeUnit.MILLISECONDS)).isTrue();

    // 2. 通过实际派发入口 AiChatStreamLifecycle.subscribe 验证慢工具超时取消与终态收尾
    CountDownLatch lifecycleStmtCancelled = new CountDownLatch(1);
    Statement lifecycleStmt = mock(Statement.class);
    when(lifecycleStmt.getQueryTimeout()).thenReturn(0);
    when(lifecycleStmt.isClosed()).thenReturn(false);
    org.mockito.Mockito.doAnswer(
            inv -> {
              lifecycleStmtCancelled.countDown();
              return null;
            })
        .when(lifecycleStmt)
        .cancel();
    ToolCallback lifecycleSqlTool =
        buildTool(
            "slowSqlLifecycle",
            args -> {
              try {
                Invocation prepareInv =
                    new Invocation(
                        handler,
                        StatementHandler.class.getMethod(
                            "prepare", Connection.class, Integer.class),
                        new Object[] {null, null}) {
                      @Override
                      public Object proceed() {
                        return lifecycleStmt;
                      }
                    };
                Statement stmt = (Statement) interceptor.intercept(prepareInv);
                Invocation queryInv =
                    new Invocation(
                        handler,
                        StatementHandler.class.getMethod(
                            "query",
                            Statement.class,
                            org.apache.ibatis.session.ResultHandler.class),
                        new Object[] {stmt, null}) {
                      @Override
                      public Object proceed() {
                        try {
                          lifecycleStmtCancelled.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException interrupted) {
                          Thread.currentThread().interrupt();
                        }
                        return List.of();
                      }
                    };
                interceptor.intercept(queryInv);
              } catch (Throwable t) {
                throw new RuntimeException(t);
              }
              return "{}";
            });
    ChatResponse lcSlowResp =
        toolCallResponse(
            List.of(new AssistantMessage.ToolCall("lc-1", "function", "slowSqlLifecycle", "{}")),
            5,
            5,
            10);
    when(modelProvider.streamChat(any(Prompt.class), any(ModelCallOptions.class)))
        .thenReturn(Flux.just(lcSlowResp));
    RecordingSseEmitter emitter = new RecordingSseEmitter();
    TurnExecutionBudget lcBudget = TurnExecutionBudget.withMillis("gen-lc-jdbc", 100L, 5, 5, 1);
    AiStreamRegistry.ActiveStream active =
        new AiStreamRegistry.ActiveStream(9L, emitter, "gen-lc-jdbc");
    active.setAssistantMessageId(94L);
    active.setContext(
        AiChatStreamContext.initial(
            9L,
            emitter,
            new ArrayList<>(List.of(new UserMessage("实际派发超时测试"))),
            List.of(lifecycleSqlTool),
            System.currentTimeMillis(),
            buildUser(42L),
            false,
            lcBudget));
    registry.register(9L, active);
    when(assistantMessageStore.complete(eq(94L), anyString(), anyString(), eq(10)))
        .thenReturn(true);

    lifecycle.subscribe(active, active.getContext());

    assertThat(lifecycleStmtCancelled.await(1, TimeUnit.SECONDS)).isTrue();
    assertThat(active.isFinished()).isTrue();
    assertThat(lcBudget.stopReason()).isEqualTo(TurnExecutionBudget.REASON_TOTAL_TIMEOUT);
  }

  @Test
  @DisplayName("R1钩子清理：prepare 成功但未进入 query/update（parameterize 异常或作用域退出/关闭）时清理取消钩子")
  void statementInterceptor_cleansUpHooksWhenPrepareSucceedsWithoutQueryOrUpdate()
      throws Throwable {
    TurnDeadlineStatementInterceptor interceptor = new TurnDeadlineStatementInterceptor();
    StatementHandler handler = mock(StatementHandler.class);

    // 场景 A：prepare 成功 → parameterize 抛异常（未进入 query/update）→ 钩子必须立即清理
    Statement stmtParamFail = mock(Statement.class);
    when(stmtParamFail.getQueryTimeout()).thenReturn(0);
    lenient().when(stmtParamFail.isClosed()).thenReturn(false);

    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    TurnExecutionDeadlineHolder.DeadlineScope prev = TurnExecutionDeadlineHolder.enter(deadline);
    try {
      Invocation prepareInv =
          new Invocation(
              handler,
              StatementHandler.class.getMethod("prepare", Connection.class, Integer.class),
              new Object[] {null, null}) {
            @Override
            public Object proceed() {
              return stmtParamFail;
            }
          };
      interceptor.intercept(prepareInv);
      Invocation paramInv =
          new Invocation(
              handler,
              StatementHandler.class.getMethod("parameterize", Statement.class),
              new Object[] {stmtParamFail}) {
            @Override
            public Object proceed() {
              throw new IllegalStateException("参数绑定失败");
            }
          };
      org.assertj.core.api.Assertions.assertThatThrownBy(() -> interceptor.intercept(paramInv))
          .isInstanceOf(IllegalStateException.class);
      TurnExecutionDeadlineHolder.current().cancel();
      verify(stmtParamFail, org.mockito.Mockito.never()).cancel();
    } finally {
      TurnExecutionDeadlineHolder.exit(prev);
    }
    Map<?, ?> hooksMap = (Map<?, ?>) ReflectionTestUtils.getField(interceptor, "registeredHooks");
    assertThat(hooksMap).isEmpty();

    // 场景 B：prepare 成功 → 未调用 parameterize/query/update 直接退出作用域 → 退出时清理拦截器登记与作用域钩子
    Statement stmtAbandoned = mock(Statement.class);
    when(stmtAbandoned.getQueryTimeout()).thenReturn(0);
    lenient().when(stmtAbandoned.isClosed()).thenReturn(false);
    TurnExecutionDeadlineHolder.DeadlineScope prev2 =
        TurnExecutionDeadlineHolder.enter(System.nanoTime() + TimeUnit.SECONDS.toNanos(10));
    TurnExecutionDeadlineHolder.DeadlineScope scope2 = TurnExecutionDeadlineHolder.current();
    try {
      Invocation prepareInv2 =
          new Invocation(
              handler,
              StatementHandler.class.getMethod("prepare", Connection.class, Integer.class),
              new Object[] {null, null}) {
            @Override
            public Object proceed() {
              return stmtAbandoned;
            }
          };
      interceptor.intercept(prepareInv2);
      assertThat(hooksMap).hasSize(1);
    } finally {
      TurnExecutionDeadlineHolder.exit(prev2);
    }
    assertThat(hooksMap).isEmpty();
    scope2.cancel();
    verify(stmtAbandoned, org.mockito.Mockito.never()).cancel();
  }

  @Test
  @DisplayName("R1兼容路径：缺少 ModelProvider、thinking 关闭且未指定模型时，ChatClient 仍关闭内部工具环并由同一外层预算计数和派发")
  @SuppressWarnings("unchecked")
  void
      chatClientCompatibilityPath_withoutModelProviderThinkingOrModelOverride_usesOuterBudgetAndCoordinator()
          throws InterruptedException {
    ObjectProvider<ModelProvider> emptyModelProvider = mock(ObjectProvider.class);
    when(emptyModelProvider.getIfAvailable()).thenReturn(null);
    ReflectionTestUtils.setField(lifecycle, "modelProviderProvider", emptyModelProvider);

    ChatModel fakeChatModel = mock(ChatModel.class);
    ChatClient.Builder realBuilder = ChatClient.builder(fakeChatModel);
    ReflectionTestUtils.setField(lifecycle, "chatClientBuilder", realBuilder);

    AtomicInteger executedTools = new AtomicInteger(0);
    ToolCallback queryTool =
        buildTool(
            "queryContract",
            args -> {
              int n = executedTools.incrementAndGet();
              return "{\"contract\":\"CC-" + n + "\"}";
            });

    List<ToolCallingChatOptions> capturedOptions = new ArrayList<>();
    AtomicInteger modelCalls = new AtomicInteger(0);
    when(fakeChatModel.stream(any(Prompt.class)))
        .thenAnswer(
            inv -> {
              Prompt prompt = inv.getArgument(0);
              assertThat(prompt.getOptions()).isInstanceOf(ToolCallingChatOptions.class);
              ToolCallingChatOptions toolOpts = (ToolCallingChatOptions) prompt.getOptions();
              capturedOptions.add(toolOpts);
              assertThat(toolOpts.getInternalToolExecutionEnabled()).isEqualTo(Boolean.FALSE);
              int step = modelCalls.incrementAndGet();
              if (step <= 3 && !toolOpts.getToolCallbacks().isEmpty()) {
                return Flux.just(
                    toolCallResponse(
                        List.of(
                            new AssistantMessage.ToolCall(
                                "cc-" + step,
                                "function",
                                "queryContract",
                                "{\"page\":" + step + "}")),
                        10,
                        5,
                        15));
              }
              assertThat(toolOpts.getToolCallbacks()).isEmpty();
              return Flux.just(textResponse("兼容路径基于 CC-1 和 CC-2 完成汇总。", 20, 10, 30));
            });

    RecordingSseEmitter emitter = new RecordingSseEmitter();
    TurnExecutionBudget budget = TurnExecutionBudget.create("gen-cc-compat", 30, 6, 2, 1);
    AiStreamRegistry.ActiveStream active =
        new AiStreamRegistry.ActiveStream(9L, emitter, "gen-cc-compat");
    active.setAssistantMessageId(95L);
    // thinking=false, modelOverride=null
    active.setContext(
        AiChatStreamContext.initial(
            9L,
            emitter,
            new ArrayList<>(List.of(new UserMessage("兼容路径查合同"))),
            List.of(queryTool),
            System.currentTimeMillis(),
            buildUser(42L),
            false,
            budget));
    registry.register(9L, active);
    when(assistantMessageStore.complete(eq(95L), anyString(), anyString(), eq(75)))
        .thenReturn(true);

    lifecycle.subscribe(active, active.getContext());
    long compatDeadline = System.currentTimeMillis() + 5000L;
    while (!active.isCompleted() && System.currentTimeMillis() < compatDeadline) {
      Thread.sleep(10L);
    }

    assertThat(active.isFinished()).isTrue();
    assertThat(executedTools.get()).isEqualTo(2);
    assertThat(budget.toolCallsUsed()).isEqualTo(2);
    assertThat(budget.modelCallsUsed()).isEqualTo(4);
    assertThat(capturedOptions).hasSize(4);
    assertThat(active.getPartialAnswer().toString()).contains("CC-1").contains("CC-2");
    ArgumentCaptor<TokenUsageRecord> usageCaptor = ArgumentCaptor.forClass(TokenUsageRecord.class);
    verify(tokenUsageRecorder, times(1)).record(usageCaptor.capture());
    assertThat(usageCaptor.getValue().totalTokens()).isEqualTo(75L);
  }

  private ToolCallback buildTool(
      String name, java.util.function.Function<Map<String, Object>, String> fn) {
    return FunctionToolCallback.<Map<String, Object>, String>builder(name, fn)
        .description(name)
        .inputType(new ParameterizedTypeReference<Map<String, Object>>() {})
        .build();
  }

  private ChatResponse toolCallResponse(
      List<AssistantMessage.ToolCall> toolCalls, int prompt, int completion, int total) {
    AssistantMessage msg = new AssistantMessage("", Map.of(), toolCalls);
    return responseWith(msg, prompt, completion, total);
  }

  private ChatResponse textResponse(String text, int prompt, int completion, int total) {
    return responseWith(new AssistantMessage(text), prompt, completion, total);
  }

  private ChatResponse responseWith(AssistantMessage msg, int prompt, int completion, int total) {
    ChatResponse response = mock(ChatResponse.class);
    Generation generation = mock(Generation.class);
    when(response.getResult()).thenReturn(generation);
    when(generation.getOutput()).thenReturn(msg);
    ChatResponseMetadata metadata = mock(ChatResponseMetadata.class);
    Usage usage = mock(Usage.class);
    when(response.getMetadata()).thenReturn(metadata);
    when(metadata.getUsage()).thenReturn(usage);
    lenient().when(usage.getPromptTokens()).thenReturn(prompt);
    lenient().when(usage.getCompletionTokens()).thenReturn(completion);
    lenient().when(usage.getTotalTokens()).thenReturn(total);
    return response;
  }

  private RoleAO buildUser(Long id) {
    RoleAO user = new RoleAO();
    user.setId(id);
    user.setRoleId(3L);
    return user;
  }

  private static final class RecordingSseEmitter extends SseEmitter {
    private final List<String> frames = new ArrayList<>();

    @Override
    public synchronized void send(SseEventBuilder builder) {
      StringBuilder sb = new StringBuilder();
      builder.build().forEach(part -> sb.append(part.getData()));
      frames.add(sb.toString());
    }

    @Override
    public synchronized void complete() {
      // no-op for test capture
    }
  }
}
