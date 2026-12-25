package com.slz.crm.server.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.slz.crm.pojo.ao.RoleAO;
import com.slz.crm.pojo.entity.AiSessionEntity;
import com.slz.crm.server.ai.AiAssistantMessageStore;
import com.slz.crm.server.ai.AiChatMetrics;
import com.slz.crm.server.ai.AiChatPromptService;
import com.slz.crm.server.ai.AiChatResume;
import com.slz.crm.server.ai.AiChatSseEventWriter;
import com.slz.crm.server.ai.AiChatStreamContext;
import com.slz.crm.server.ai.AiChatStreamHeartbeat;
import com.slz.crm.server.ai.AiChatStreamLifecycle;
import com.slz.crm.server.ai.AiStreamRegistry;
import com.slz.crm.server.properties.AiProperties;
import com.slz.crm.server.service.AiMessageService;
import com.slz.crm.server.service.AiSessionService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;

/**
 * 活跃续传的连接替换与旧连接清理竞态回归。
 *
 * <p>用例只以外部可观察的 emitter 归属、订阅生命周期、注册表和终态落库为断言；并发用例允许清理先认领终态或续传先完成替换这两种合法顺序。
 */
class AiChatResumeRaceTest {

  @Test
  void cleanupAndResumeRaceNeverCancelsSwitchedActiveGeneration() throws Exception {
    LifecycleFixture fixture = new LifecycleFixture();
    BlockingDisposable subscription = new BlockingDisposable();
    RecordingEmitter previous = new RecordingEmitter();
    RecordingEmitter replacement = new RecordingEmitter();
    AiStreamRegistry.ActiveStream active = activeStream(fixture, previous, subscription);
    fixture.writer.sendBufferedEvent(
        active, "start", fixture.writer.toStartJson("7", 70L, active.getGenerationId()));
    fixture.writer.sendBufferedEvent(active, "delta", fixture.writer.toDeltaJson("中文增量"));
    AiChatEmitterCallbacks.bind(active, previous, fixture.lifecycle);

    FutureTask<Void> disconnectTask = new FutureTask<>(previous.completion, null);
    Thread disconnectThread = new Thread(disconnectTask, "old-emitter-disconnect");
    disconnectThread.setDaemon(true);
    disconnectThread.start();
    assertThat(subscription.disposeEntered.await(5, TimeUnit.SECONDS)).as("旧连接回调应先进入清理").isTrue();

    FutureTask<Boolean> resumeTask =
        new FutureTask<>(
            () -> fixture.writer.resume(active, replacement, active.getGenerationId() + ":1"));
    Thread resumeThread = new Thread(resumeTask, "active-resume-switch");
    resumeThread.setDaemon(true);
    resumeThread.start();
    boolean resumed = false;
    boolean switched = false;
    boolean terminalReplayClosed = false;
    try {
      resumed = resumeTask.get(5, TimeUnit.SECONDS);
      switched = active.getEmitter() == replacement;
      terminalReplayClosed = !switched && replacement.isCompleted();
      assertThat(switched || terminalReplayClosed).as("续传只能先完成替换，或看到清理已认领终态并只重放关闭").isTrue();
      if (switched) {
        AiChatEmitterCallbacks.bind(active, replacement, fixture.lifecycle);
      }
    } finally {
      subscription.allowDispose.countDown();
      disconnectTask.get(5, TimeUnit.SECONDS);
      assertThat(resumeThread.isAlive()).isFalse();
      fixture.close();
    }

    assertThat(resumed).isTrue();
    if (switched) {
      assertThat(active.isFinished()).as("换连接先完成后，旧连接回调不得标记同一个 generation 结束").isFalse();
      assertThat(fixture.registry.get(7L)).isSameAs(active);
      assertThat(subscription.isDisposed()).as("换连接先完成后，旧连接回调不得释放仍活跃的模型订阅").isFalse();
      assertThat(replacement.isCompleted()).isFalse();
      verify(fixture.store, times(0)).complete(eq(70L), anyString(), anyString(), any());
    } else {
      assertThat(terminalReplayClosed).isTrue();
      assertThat(active.isFinished()).isTrue();
      assertThat(fixture.registry.get(7L)).isNull();
      assertThat(subscription.isDisposed()).isTrue();
      assertThat(active.getEmitter()).isSameAs(previous);
      verify(fixture.store, times(1))
          .complete(eq(70L), eq(""), eq("{\"interrupted\":true}"), eq(0));
    }
  }

  @Test
  void cleanupFirstThenResumeReplaysAndClosesWithoutAttachingOrFinishingTwice() {
    LifecycleFixture fixture = new LifecycleFixture();
    CountingDisposable subscription = new CountingDisposable();
    RecordingEmitter previous = new RecordingEmitter();
    RecordingEmitter replacement = new RecordingEmitter();
    AiStreamRegistry.ActiveStream active = activeStream(fixture, previous, subscription);
    fixture.writer.sendBufferedEvent(
        active, "start", fixture.writer.toStartJson("7", 70L, active.getGenerationId()));
    fixture.writer.sendBufferedEvent(active, "delta", fixture.writer.toDeltaJson("中文增量"));
    AiChatEmitterCallbacks.bind(active, previous, fixture.lifecycle);

    previous.completion.run();

    assertThat(active.isFinished()).isTrue();
    assertThat(fixture.registry.get(7L)).isNull();
    assertThat(subscription.isDisposed()).isTrue();
    verify(fixture.store, times(1)).complete(eq(70L), eq(""), eq("{\"interrupted\":true}"), eq(0));

    boolean resumed = fixture.writer.resume(active, replacement, active.getGenerationId() + ":1");

    assertThat(resumed).isTrue();
    assertThat(active.getEmitter()).isSameAs(previous);
    assertThat(replacement.isCompleted()).isTrue();
    assertThat(active.isFinished()).isTrue();
    assertThat(fixture.registry.get(7L)).isNull();
    assertThat(subscription.disposeCalls()).isEqualTo(1);
    verify(fixture.store, times(1)).complete(eq(70L), eq(""), eq("{\"interrupted\":true}"), eq(0));
    fixture.close();
  }

  @Test
  void resumeRegistersReplacementCallbacksBeforePublishingTheReplacement() {
    AiStreamRegistry registry = new AiStreamRegistry();
    AiChatSseEventWriter writer = new AiChatSseEventWriter();
    RecordingEmitter previous = new RecordingEmitter();
    RecordingEmitter replacement = new RecordingEmitter();
    AiStreamRegistry.ActiveStream active = new AiStreamRegistry.ActiveStream(7L, previous, "gen-7");
    registry.register(7L, active);
    AiChatStreamLifecycle lifecycle = mock(AiChatStreamLifecycle.class);
    AtomicInteger cleanupCalls = new AtomicInteger();
    doAnswer(
            invocation -> {
              cleanupCalls.incrementAndGet();
              return null;
            })
        .when(lifecycle)
        .cleanup(any(AiStreamRegistry.ActiveStream.class), anyString());
    BiConsumer<AiStreamRegistry.ActiveStream, SseEmitter> productionBinder =
        AiChatEmitterCallbacks.binder(lifecycle);
    AtomicReference<SseEmitter> emitterSeenByBinder = new AtomicReference<>();
    BiConsumer<AiStreamRegistry.ActiveStream, SseEmitter> binder =
        (stream, emitter) -> {
          emitterSeenByBinder.set(stream.getEmitter());
          productionBinder.accept(stream, emitter);
          ((RecordingEmitter) emitter).completion.run();
        };
    AiSessionService sessionService = mock(AiSessionService.class);
    when(sessionService.getOwnedSession(7L, 1L)).thenReturn(new AiSessionEntity());
    RoleAO currentUser = new RoleAO();
    currentUser.setId(1L);

    boolean handled =
        AiChatResumeSupport.resumeRequestedAndCompleted(
            currentUser,
            replacement,
            new AiChatResume("gen-7", null),
            7L,
            sessionService,
            registry,
            writer,
            binder);

    assertThat(handled).isTrue();
    assertThat(emitterSeenByBinder.get())
        .as("替换连接的回调必须在它成为当前连接之前注册，提前到达的完成事件只能忽略")
        .isSameAs(previous);
    assertThat(cleanupCalls).hasValue(0);
    assertThat(active.getEmitter()).isSameAs(replacement);
    assertThat(active.isFinished()).isFalse();
    assertThat(registry.get(7L)).isSameAs(active);
  }

  @Test
  void concurrentResumesLeaveOneCurrentEmitterAndOnlyThatEmitterClaimsTerminal() throws Exception {
    LifecycleFixture fixture = new LifecycleFixture();
    CountingDisposable subscription = new CountingDisposable();
    RecordingEmitter original = new RecordingEmitter();
    RecordingEmitter first = new RecordingEmitter();
    RecordingEmitter second = new RecordingEmitter();
    AiStreamRegistry.ActiveStream active = activeStream(fixture, original, subscription);
    AiChatEmitterCallbacks.bind(active, original, fixture.lifecycle);
    AiChatEmitterCallbacks.bind(active, first, fixture.lifecycle);
    AiChatEmitterCallbacks.bind(active, second, fixture.lifecycle);

    CountDownLatch start = new CountDownLatch(1);
    FutureTask<Boolean> firstResume =
        new FutureTask<>(
            () -> {
              start.await();
              return fixture.writer.resume(active, first, null);
            });
    FutureTask<Boolean> secondResume =
        new FutureTask<>(
            () -> {
              start.await();
              return fixture.writer.resume(active, second, null);
            });
    Thread firstThread = new Thread(firstResume, "resume-first");
    Thread secondThread = new Thread(secondResume, "resume-second");
    firstThread.setDaemon(true);
    secondThread.setDaemon(true);
    firstThread.start();
    secondThread.start();
    start.countDown();

    try {
      assertThat(firstResume.get(5, TimeUnit.SECONDS)).isTrue();
      assertThat(secondResume.get(5, TimeUnit.SECONDS)).isTrue();
    } finally {
      firstThread.join(5000);
      secondThread.join(5000);
    }

    RecordingEmitter current = (RecordingEmitter) active.getEmitter();
    RecordingEmitter superseded = current == first ? second : first;
    assertThat(current).isIn(first, second);
    assertThat(original.isCompleted()).isTrue();
    assertThat(superseded.isCompleted()).isTrue();
    assertThat(current.isCompleted()).isFalse();
    assertThat(active.isFinished()).isFalse();
    assertThat(fixture.registry.get(7L)).isSameAs(active);
    assertThat(subscription.isDisposed()).isFalse();

    original.completion.run();
    original.timeout.run();
    original.error.accept(new IOException("old connection closed"));
    superseded.completion.run();
    superseded.timeout.run();
    superseded.error.accept(new IOException("superseded connection closed"));
    assertThat(active.isFinished()).isFalse();
    assertThat(fixture.registry.get(7L)).isSameAs(active);
    assertThat(subscription.isDisposed()).isFalse();
    verify(fixture.store, times(0)).complete(eq(70L), anyString(), anyString(), any());

    current.completion.run();
    current.timeout.run();
    current.error.accept(new IOException("already claimed"));
    assertThat(active.isFinished()).isTrue();
    assertThat(fixture.registry.get(7L)).isNull();
    assertThat(subscription.disposeCalls()).isEqualTo(1);
    verify(fixture.store, times(1)).complete(eq(70L), eq(""), eq("{\"interrupted\":true}"), eq(0));
    fixture.close();
  }

  @Test
  void retiredCallbacksAfterConsecutiveResumesLeaveNormalCompletionAsOnlyCleanup()
      throws Exception {
    LifecycleFixture fixture = new LifecycleFixture();
    CountingDisposable subscription = new CountingDisposable();
    RecordingEmitter original = new RecordingEmitter();
    RecordingEmitter first = new RecordingEmitter();
    RecordingEmitter current = new RecordingEmitter();
    AiStreamRegistry.ActiveStream active = activeStream(fixture, original, subscription);
    AiChatEmitterCallbacks.bind(active, original, fixture.lifecycle);
    fixture.writer.sendBufferedEvent(
        active, "start", fixture.writer.toStartJson("7", 70L, active.getGenerationId()));
    fixture.writer.sendBufferedEvent(active, "delta", fixture.writer.toDeltaJson("答案"));

    assertThat(fixture.writer.resume(active, first, active.getGenerationId() + ":1")).isTrue();
    AiChatEmitterCallbacks.bind(active, first, fixture.lifecycle);
    assertThat(fixture.writer.resume(active, current, active.getGenerationId() + ":2")).isTrue();
    AiChatEmitterCallbacks.bind(active, current, fixture.lifecycle);
    active.getPartialAnswer().append("答案");

    original.completion.run();
    original.timeout.run();
    original.error.accept(new IOException("retired original"));
    first.completion.run();
    first.timeout.run();
    first.error.accept(new IOException("retired first replacement"));
    assertThat(active.isFinished()).isFalse();
    assertThat(fixture.registry.get(7L)).isSameAs(active);
    assertThat(subscription.disposeCalls()).isZero();
    verify(fixture.store, times(0)).complete(eq(70L), anyString(), anyString(), any());

    Field finalizerField = AiChatStreamLifecycle.class.getDeclaredField("finalizer");
    finalizerField.setAccessible(true);
    Object finalizer = finalizerField.get(fixture.lifecycle);
    Method finish =
        finalizer
            .getClass()
            .getDeclaredMethod(
                "finishStreamNormally",
                AiStreamRegistry.ActiveStream.class,
                AiChatStreamContext.class,
                String.class,
                org.springframework.ai.chat.metadata.Usage[].class,
                AtomicBoolean.class);
    finish.setAccessible(true);
    finish.invoke(
        finalizer,
        active,
        active.getContext(),
        "qwen-plus",
        new org.springframework.ai.chat.metadata.Usage[] {null},
        new AtomicBoolean(false));

    assertThat(active.isFinished()).isTrue();
    assertThat(fixture.registry.get(7L)).isNull();
    assertThat(active.getEmitter()).isSameAs(current);
    assertThat(current.isCompleted()).isTrue();
    assertThat(current.completeCalls()).isEqualTo(1);
    verify(fixture.store, times(1)).complete(eq(70L), eq("答案"), anyString(), any());

    original.completion.run();
    first.error.accept(new IOException("late retired error"));
    current.completion.run();
    current.timeout.run();
    current.error.accept(new IOException("late current callback"));
    assertThat(current.completeCalls()).isEqualTo(1);
    assertThat(subscription.disposeCalls()).isZero();
    verify(fixture.store, times(1)).complete(eq(70L), eq("答案"), anyString(), any());
    fixture.close();
  }

  private static AiStreamRegistry.ActiveStream activeStream(
      LifecycleFixture fixture, RecordingEmitter emitter, Disposable subscription) {
    AiStreamRegistry.ActiveStream active = new AiStreamRegistry.ActiveStream(7L, emitter, "gen-7");
    active.setAssistantMessageId(70L);
    active.setContext(
        AiChatStreamContext.initial(
            7L, emitter, List.of(), List.of(), System.currentTimeMillis(), null));
    active.setSubscription(subscription);
    fixture.registry.register(7L, active);
    return active;
  }

  private static final class LifecycleFixture {
    private final AiStreamRegistry registry = new AiStreamRegistry();
    private final AiChatSseEventWriter writer = new AiChatSseEventWriter();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final AiAssistantMessageStore store = mock(AiAssistantMessageStore.class);
    private final AiChatPromptService promptService = mock(AiChatPromptService.class);
    private final AiChatStreamLifecycle lifecycle;

    private LifecycleFixture() {
      AiProperties properties = new AiProperties();
      properties.setHeartbeatEnabled(false);
      properties.setFallbackModel("");
      when(store.complete(eq(70L), anyString(), anyString(), any())).thenReturn(true);
      when(promptService.getPromptVersion()).thenReturn("test-version");
      when(promptService.getPromptSource()).thenReturn(AiChatPromptService.PromptSource.FALLBACK);
      lifecycle =
          new AiChatStreamLifecycle(
              mock(ChatClient.Builder.class),
              properties,
              mock(AiMessageService.class),
              registry,
              promptService,
              writer,
              new AiChatStreamHeartbeat(properties, mock(ScheduledExecutorService.class)),
              new AiChatMetrics(meters, registry),
              store,
              "qwen-plus");
    }

    private void close() {
      meters.close();
    }
  }

  private static class RecordingEmitter extends SseEmitter {
    private Runnable completion;
    private Runnable timeout;
    private Consumer<Throwable> error;
    private final AtomicBoolean completed = new AtomicBoolean();
    private final AtomicInteger completeCalls = new AtomicInteger();

    @Override
    public void onCompletion(Runnable callback) {
      completion = callback;
      super.onCompletion(callback);
    }

    @Override
    public void onTimeout(Runnable callback) {
      timeout = callback;
      super.onTimeout(callback);
    }

    @Override
    public void onError(Consumer<Throwable> callback) {
      error = callback;
      super.onError(callback);
    }

    @Override
    public void complete() {
      completed.set(true);
      completeCalls.incrementAndGet();
      super.complete();
    }

    private boolean isCompleted() {
      return completed.get();
    }

    private int completeCalls() {
      return completeCalls.get();
    }
  }

  private static final class BlockingDisposable implements Disposable {
    private final CountDownLatch disposeEntered = new CountDownLatch(1);
    private final CountDownLatch allowDispose = new CountDownLatch(1);
    private final AtomicBoolean disposed = new AtomicBoolean();

    @Override
    public void dispose() {
      disposeEntered.countDown();
      try {
        if (!allowDispose.await(5, TimeUnit.SECONDS)) {
          throw new IllegalStateException("测试未释放模型订阅 dispose");
        }
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(interrupted);
      }
      disposed.set(true);
    }

    @Override
    public boolean isDisposed() {
      return disposed.get();
    }
  }

  private static final class CountingDisposable implements Disposable {
    private final AtomicInteger disposeCalls = new AtomicInteger();
    private final AtomicBoolean disposed = new AtomicBoolean();

    @Override
    public void dispose() {
      disposeCalls.incrementAndGet();
      disposed.set(true);
    }

    @Override
    public boolean isDisposed() {
      return disposed.get();
    }

    private int disposeCalls() {
      return disposeCalls.get();
    }
  }
}
