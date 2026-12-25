package com.slz.crm.server.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.slz.crm.server.properties.AiProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;

/** 心跳/正文写出失败与活跃续传的两种合法先后顺序。 */
class AiChatSendFailureResumeRaceTest {

  private static final Pattern EVENT_ID = Pattern.compile("(?:^|\\n)id:\\s*([^\\r\\n]+)");

  @Test
  void heartbeatOnRetiredEmitterAfterResumeDoesNotCancelGeneration() throws Exception {
    Fixture fixture = new Fixture(new AiChatSseEventWriter());
    PausingHeartbeatEmitter original = new PausingHeartbeatEmitter();
    RecordingEmitter replacement = new RecordingEmitter();
    CountingDisposable subscription = new CountingDisposable();
    AiStreamRegistry.ActiveStream active = fixture.active(original, subscription);
    fixture.finalizer.sendBufferedEvent(active, "delta", fixture.writer.toDeltaJson("续传前后都保留"));

    original.armPause();
    FutureTask<Void> heartbeat =
        new FutureTask<>(
            () -> {
              fixture.finalizer.sendHeartbeat(active);
              return null;
            });
    Thread heartbeatThread = start(heartbeat, "retired-heartbeat");
    try {
      assertThat(original.entered.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(fixture.writer.resume(active, replacement, "gen-7:1")).isTrue();
      assertThat(active.getEmitter()).isSameAs(replacement);
      assertThat(original.isCompleted()).isTrue();
    } finally {
      original.release.countDown();
      heartbeat.get(5, TimeUnit.SECONDS);
      heartbeatThread.join(5000);
    }

    assertThat(original.failedSend).isTrue();
    assertThat(active.isFinished()).isFalse();
    assertThat(fixture.registry.get(7L)).isSameAs(active);
    assertThat(subscription.disposeCalls()).isZero();
    assertThat(replacement.isCompleted()).isFalse();
    assertThat(
            fixture.finalizer.sendBufferedEvent(active, "delta", fixture.writer.toDeltaJson("后续")))
        .isTrue();
    assertThat(replacement.ids()).containsExactly("gen-7:2", "gen-7:3");
    fixture.close();
  }

  @Test
  void heartbeatOnCurrentEmitterClaimsTerminalBeforeResume() {
    Fixture fixture = new Fixture(new AiChatSseEventWriter());
    FailingEmitter original = new FailingEmitter();
    RecordingEmitter replacement = new RecordingEmitter();
    CountingDisposable subscription = new CountingDisposable();
    AiStreamRegistry.ActiveStream active = fixture.active(original, subscription);
    fixture.finalizer.sendBufferedEvent(active, "delta", fixture.writer.toDeltaJson("当前连接失败前已交付"));
    original.failNextSend();

    fixture.finalizer.sendHeartbeat(active);

    assertThat(original.failedSend).isTrue();
    assertThat(active.isFinished()).isTrue();
    assertThat(fixture.registry.get(7L)).isNull();
    assertThat(subscription.disposeCalls()).isEqualTo(1);
    assertThat(active.getEmitter()).isSameAs(original);

    assertThat(fixture.writer.resume(active, replacement, "gen-7:0")).isTrue();
    assertThat(replacement.ids()).containsExactly("gen-7:1", "gen-7:2");
    assertThat(replacement.isCompleted()).isTrue();
    assertThat(active.getEmitter()).isSameAs(original);
    assertThat(subscription.disposeCalls()).isEqualTo(1);
    fixture.close();
  }

  @Test
  void failedDeltaOnRetiredEmitterIsReplayedOnceBeforeLaterDeltaAndDone() throws Exception {
    PausingWriter writer = new PausingWriter();
    Fixture fixture = new Fixture(writer);
    FailingEmitter original = new FailingEmitter();
    RecordingEmitter replacement = new RecordingEmitter();
    CountingDisposable subscription = new CountingDisposable();
    AiStreamRegistry.ActiveStream active = fixture.active(original, subscription);
    fixture.finalizer.sendBufferedEvent(active, "delta", fixture.writer.toDeltaJson("续传前已收到"));
    original.failNextSend();

    FutureTask<Boolean> failedDelta =
        new FutureTask<>(
            () ->
                fixture.finalizer.sendBufferedEvent(
                    active, "delta", fixture.writer.toDeltaJson("失败帧")));
    Thread writeThread = start(failedDelta, "retired-delta-write");
    assertThat(writer.failureReturned.await(5, TimeUnit.SECONDS)).isTrue();
    try {
      assertThat(original.failedSend).isTrue();
      assertThat(fixture.writer.resume(active, replacement, "gen-7:2")).isTrue();
      assertThat(active.getEmitter()).isSameAs(replacement);
      assertThat(replacement.ids()).containsExactly("gen-7:3");
      assertThat(replacement.frames.get(0)).contains("失败帧");
    } finally {
      writer.releaseFailure.countDown();
      assertThat(failedDelta.get(5, TimeUnit.SECONDS)).isTrue();
      writeThread.join(5000);
    }

    assertThat(active.isFinished()).isFalse();
    assertThat(fixture.registry.get(7L)).isSameAs(active);
    assertThat(subscription.disposeCalls()).isZero();
    assertThat(replacement.isCompleted()).isFalse();
    assertThat(
            fixture.finalizer.sendBufferedEvent(active, "delta", fixture.writer.toDeltaJson("后续帧")))
        .isTrue();
    assertThat(
            fixture.finalizer.sendBufferedEvent(
                active, "done", fixture.writer.toDoneJson("7", null)))
        .isTrue();
    assertThat(replacement.ids()).containsExactly("gen-7:3", "gen-7:4", "gen-7:5");
    assertThat(replacement.frames.get(1)).contains("后续帧");
    assertThat(replacement.frames.get(2)).contains("done");
    assertThat(active.getEventBuffer().eventsAfter("gen-7:0"))
        .extracting(AiSseEventBuffer.BufferedEvent::eventId)
        .containsExactly("gen-7:1", "gen-7:2", "gen-7:3", "gen-7:4", "gen-7:5");
    fixture.close();
  }

  @Test
  void failedDeltaOnCurrentEmitterClaimsTerminalBeforeTerminalReplay() {
    Fixture fixture = new Fixture(new AiChatSseEventWriter());
    FailingEmitter original = new FailingEmitter();
    RecordingEmitter replacement = new RecordingEmitter();
    CountingDisposable subscription = new CountingDisposable();
    AiStreamRegistry.ActiveStream active = fixture.active(original, subscription);
    fixture.finalizer.sendBufferedEvent(active, "delta", fixture.writer.toDeltaJson("此前已成功交付"));
    original.failNextSend();

    boolean sent =
        fixture.finalizer.sendBufferedEvent(active, "delta", fixture.writer.toDeltaJson("当前连接失败帧"));

    assertThat(sent).isFalse();
    assertThat(original.failedSend).isTrue();
    assertThat(active.isFinished()).isTrue();
    assertThat(fixture.registry.get(7L)).isNull();
    assertThat(subscription.disposeCalls()).isEqualTo(1);
    assertThat(active.getEventBuffer().eventsAfter("gen-7:0"))
        .extracting(AiSseEventBuffer.BufferedEvent::eventId)
        .containsExactly("gen-7:1", "gen-7:2");

    assertThat(fixture.writer.resume(active, replacement, "gen-7:0")).isTrue();
    assertThat(replacement.ids()).containsExactly("gen-7:1", "gen-7:2");
    assertThat(replacement.isCompleted()).isTrue();
    assertThat(active.getEmitter()).isSameAs(original);
    assertThat(subscription.disposeCalls()).isEqualTo(1);
    fixture.close();
  }

  @Test
  void currentFailureNearAndAtCountLimitKeepsEveryRetainedFrame() {
    for (int retained : new int[] {999, 1000}) {
      Fixture fixture = new Fixture(new AiChatSseEventWriter());
      try {
        FailingEmitter original = new FailingEmitter();
        RecordingEmitter replacement = new RecordingEmitter();
        CountingDisposable subscription = new CountingDisposable();
        AiStreamRegistry.ActiveStream active = fixture.active(original, subscription);
        for (int i = 1; i < retained; i++) {
          assertThat(
                  fixture.finalizer.sendBufferedEvent(
                      active, "delta", fixture.writer.toDeltaJson("窗口" + i)))
              .isTrue();
        }
        List<String> before = ids(active.getEventBuffer().eventsAfter("gen-7:0"));
        assertThat(before).hasSize(retained);
        assertThat(before.get(0)).isEqualTo("gen-7:1");
        original.failNextSend();

        boolean accepted =
            fixture.finalizer.sendBufferedEvent(
                active, "delta", fixture.writer.toDeltaJson("当前连接失败帧"));

        assertThat(accepted).isFalse();
        assertThat(active.isFinished()).isTrue();
        assertThat(fixture.registry.get(7L)).isNull();
        assertThat(subscription.disposeCalls()).isEqualTo(1);
        assertThat(ids(active.getEventBuffer().eventsAfter("gen-7:0")))
            .containsExactlyElementsOf(before);
        assertThat(fixture.writer.resume(active, replacement, "gen-7:0")).isTrue();
        assertThat(replacement.ids()).containsExactlyElementsOf(before);
        assertThat(replacement.frames).noneMatch(frame -> frame.contains("当前连接失败帧"));
        assertThat(replacement.isCompleted()).isTrue();
        assertThat(subscription.disposeCalls()).isEqualTo(1);
        assertThat(active.getEmitter()).isSameAs(original);
      } finally {
        fixture.close();
      }
    }
  }

  @Test
  void currentFailureAtByteLimitKeepsEveryRetainedFrame() {
    Fixture fixture = new Fixture(new AiChatSseEventWriter());
    FailingEmitter original = new FailingEmitter();
    RecordingEmitter replacement = new RecordingEmitter();
    CountingDisposable subscription = new CountingDisposable();
    AiStreamRegistry.ActiveStream active = fixture.active(original, subscription);
    for (int i = 0; i < 5; i++) {
      assertThat(
              fixture.finalizer.sendBufferedEvent(
                  active, "delta", fixture.writer.toDeltaJson("x".repeat(60_000))))
          .isTrue();
    }
    List<String> before = ids(active.getEventBuffer().eventsAfter("gen-7:1"));
    assertThat(before).containsExactly("gen-7:3", "gen-7:4", "gen-7:5", "gen-7:6");
    original.failNextSend();

    boolean accepted =
        fixture.finalizer.sendBufferedEvent(
            active, "delta", fixture.writer.toDeltaJson("x".repeat(120_000)));

    assertThat(accepted).isFalse();
    assertThat(active.isFinished()).isTrue();
    assertThat(fixture.registry.get(7L)).isNull();
    assertThat(subscription.disposeCalls()).isEqualTo(1);
    assertThat(ids(active.getEventBuffer().eventsAfter("gen-7:1")))
        .containsExactlyElementsOf(before);
    assertThat(fixture.writer.resume(active, replacement, "gen-7:1")).isTrue();
    assertThat(replacement.ids()).containsExactlyElementsOf(before);
    assertThat(replacement.isCompleted()).isTrue();
    assertThat(subscription.disposeCalls()).isEqualTo(1);
    fixture.close();
  }

  @Test
  void resumeFirstAtCountLimitReplaysFailedFrameOnceAndContinuesGeneration() throws Exception {
    PausingWriter writer = new PausingWriter();
    Fixture fixture = new Fixture(writer);
    FailingEmitter original = new FailingEmitter();
    RecordingEmitter replacement = new RecordingEmitter();
    CountingDisposable subscription = new CountingDisposable();
    AiStreamRegistry.ActiveStream active = fixture.active(original, subscription);
    for (int i = 1; i < 1000; i++) {
      assertThat(fixture.finalizer.sendBufferedEvent(active, "delta", writer.toDeltaJson("窗口" + i)))
          .isTrue();
    }
    original.failNextSend();
    FutureTask<Boolean> failedDelta =
        new FutureTask<>(
            () -> fixture.finalizer.sendBufferedEvent(active, "delta", writer.toDeltaJson("失败帧")));
    Thread writeThread = start(failedDelta, "resume-first-count");
    assertThat(writer.failureReturned.await(5, TimeUnit.SECONDS)).isTrue();
    try {
      assertThat(writer.resume(active, replacement, "gen-7:1")).isTrue();
      assertThat(replacement.ids()).hasSize(1000);
      assertThat(replacement.ids().get(0)).isEqualTo("gen-7:2");
      assertThat(replacement.ids().get(999)).isEqualTo("gen-7:1001");
      assertThat(replacement.frames.get(999)).contains("失败帧");
      assertThat(active.getEmitter()).isSameAs(replacement);
    } finally {
      writer.releaseFailure.countDown();
      assertThat(failedDelta.get(5, TimeUnit.SECONDS)).isTrue();
      writeThread.join(5000);
    }
    assertThat(active.isFinished()).isFalse();
    assertThat(fixture.registry.get(7L)).isSameAs(active);
    assertThat(subscription.disposeCalls()).isZero();
    assertThat(replacement.isCompleted()).isFalse();
    assertThat(fixture.finalizer.sendBufferedEvent(active, "delta", writer.toDeltaJson("后续帧")))
        .isTrue();
    assertThat(fixture.finalizer.sendBufferedEvent(active, "done", writer.toDoneJson("7", null)))
        .isTrue();
    assertThat(replacement.ids().subList(999, 1002))
        .containsExactly("gen-7:1001", "gen-7:1002", "gen-7:1003");
    assertThat(replacement.ids()).filteredOn(id -> id.equals("gen-7:1001")).hasSize(1);
    assertThat(active.getEventBuffer().eventsAfter("gen-7:1000"))
        .extracting(AiSseEventBuffer.BufferedEvent::eventId)
        .containsExactly("gen-7:1001", "gen-7:1002", "gen-7:1003");
    fixture.close();
  }

  @Test
  void resumeFirstAtByteLimitReplaysFailedFrameOnceAndContinuesGeneration() throws Exception {
    PausingWriter writer = new PausingWriter();
    Fixture fixture = new Fixture(writer);
    FailingEmitter original = new FailingEmitter();
    RecordingEmitter replacement = new RecordingEmitter();
    CountingDisposable subscription = new CountingDisposable();
    AiStreamRegistry.ActiveStream active = fixture.active(original, subscription);
    for (int i = 0; i < 5; i++) {
      assertThat(
              fixture.finalizer.sendBufferedEvent(
                  active, "delta", writer.toDeltaJson("x".repeat(60_000))))
          .isTrue();
    }
    original.failNextSend();
    FutureTask<Boolean> failedDelta =
        new FutureTask<>(
            () ->
                fixture.finalizer.sendBufferedEvent(
                    active, "delta", writer.toDeltaJson("x".repeat(120_000))));
    Thread writeThread = start(failedDelta, "resume-first-bytes");
    assertThat(writer.failureReturned.await(5, TimeUnit.SECONDS)).isTrue();
    try {
      assertThat(writer.resume(active, replacement, "gen-7:1")).isTrue();
      assertThat(replacement.ids()).containsExactly("gen-7:5", "gen-7:6", "gen-7:7");
      assertThat(replacement.frames.get(2)).contains("x".repeat(120_000));
      assertThat(active.getEmitter()).isSameAs(replacement);
    } finally {
      writer.releaseFailure.countDown();
      assertThat(failedDelta.get(5, TimeUnit.SECONDS)).isTrue();
      writeThread.join(5000);
    }
    assertThat(active.isFinished()).isFalse();
    assertThat(fixture.registry.get(7L)).isSameAs(active);
    assertThat(subscription.disposeCalls()).isZero();
    assertThat(replacement.isCompleted()).isFalse();
    assertThat(fixture.finalizer.sendBufferedEvent(active, "delta", writer.toDeltaJson("后续帧")))
        .isTrue();
    assertThat(fixture.finalizer.sendBufferedEvent(active, "done", writer.toDoneJson("7", null)))
        .isTrue();
    assertThat(replacement.ids().subList(2, 5)).containsExactly("gen-7:7", "gen-7:8", "gen-7:9");
    fixture.close();
  }

  @Test
  void replayFailureLeavesPendingFailureUncommittedUntilTerminalClaim() throws Exception {
    PausingWriter writer = new PausingWriter();
    Fixture fixture = new Fixture(writer);
    FailingEmitter original = new FailingEmitter();
    RecordingEmitter replacement = new RecordingEmitter();
    CountingDisposable subscription = new CountingDisposable();
    AiStreamRegistry.ActiveStream active = fixture.active(original, subscription);
    for (int i = 1; i < 1000; i++) {
      assertThat(fixture.finalizer.sendBufferedEvent(active, "delta", writer.toDeltaJson("窗口" + i)))
          .isTrue();
    }
    List<String> before = ids(active.getEventBuffer().eventsAfter("gen-7:0"));
    assertThat(before).hasSize(1000);
    original.failNextSend();
    FutureTask<Boolean> failedDelta =
        new FutureTask<>(
            () -> fixture.finalizer.sendBufferedEvent(active, "delta", writer.toDeltaJson("失败帧")));
    Thread writeThread = start(failedDelta, "replay-failure");
    assertThat(writer.failureReturned.await(5, TimeUnit.SECONDS)).isTrue();
    FailingEmitter badReplay = new FailingEmitter();
    badReplay.failNextSend();
    try {
      assertThat(writer.resume(active, badReplay, "gen-7:0")).isFalse();
      assertThat(active.isFinished()).isFalse();
      assertThat(active.getEmitter()).isSameAs(original);
      assertThat(fixture.registry.get(7L)).isSameAs(active);
      assertThat(subscription.disposeCalls()).isZero();
      assertThat(badReplay.isCompleted()).isFalse();
    } finally {
      writer.releaseFailure.countDown();
      assertThat(failedDelta.get(5, TimeUnit.SECONDS)).isFalse();
      writeThread.join(5000);
    }
    assertThat(active.isFinished()).isTrue();
    assertThat(fixture.registry.get(7L)).isNull();
    assertThat(subscription.disposeCalls()).isEqualTo(1);
    assertThat(ids(active.getEventBuffer().eventsAfter("gen-7:0")))
        .containsExactlyElementsOf(before);
    assertThat(writer.resume(active, replacement, "gen-7:0")).isTrue();
    assertThat(replacement.ids()).containsExactlyElementsOf(before);
    assertThat(replacement.isCompleted()).isTrue();
    assertThat(subscription.disposeCalls()).isEqualTo(1);
    fixture.close();
  }

  @Test
  void retiredHeartbeatDoesNotEvictReplayWindowAtCountLimit() throws Exception {
    assertRetiredHeartbeatPreservesWindow(false);
  }

  @Test
  void retiredHeartbeatDoesNotEvictReplayWindowAtByteLimit() throws Exception {
    assertRetiredHeartbeatPreservesWindow(true);
  }

  @Test
  void retiredHeartbeatAndFailedReplayLeavePendingFrameUncommittedAndConnectionUnchanged()
      throws Exception {
    PausingWriter writer = new PausingWriter();
    Fixture fixture = new Fixture(writer);
    try {
      FailingEmitter original = new FailingEmitter();
      FailingEmitter replacement = new FailingEmitter();
      CountingDisposable subscription = new CountingDisposable();
      AiStreamRegistry.ActiveStream active = fixture.active(original, subscription);
      for (int i = 0; i < 1000; i++) {
        assertThat(
                fixture.finalizer.sendBufferedEvent(active, "delta", writer.toDeltaJson("窗口" + i)))
            .isTrue();
      }
      String lastEventId = "gen-7:1";
      List<String> expected = ids(active.getEventBuffer().eventsAfter(lastEventId));
      assertThat(expected).hasSize(1000).first().isEqualTo("gen-7:2");

      original.failNextSend();
      writer.armHeartbeatPause();
      FutureTask<Void> heartbeat =
          new FutureTask<>(
              () -> {
                fixture.finalizer.sendHeartbeat(active);
                return null;
              });
      Thread heartbeatThread = start(heartbeat, "retired-heartbeat-before-failed-replay");
      FutureTask<Boolean> failedDelta = null;
      Thread writeThread = null;
      try {
        assertThat(writer.heartbeatReturned.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(writer.resume(active, replacement, lastEventId)).isTrue();
        assertThat(active.getEmitter()).isSameAs(replacement);

        replacement.failNextSend();
        failedDelta =
            new FutureTask<>(
                () ->
                    fixture.finalizer.sendBufferedEvent(
                        active, "delta", writer.toDeltaJson("待判定失败帧")));
        writeThread = start(failedDelta, "pending-delta-before-failed-replay");
        assertThat(writer.failureReturned.await(5, TimeUnit.SECONDS)).isTrue();

        writer.releaseHeartbeat.countDown();
        heartbeat.get(5, TimeUnit.SECONDS);
        heartbeatThread.join(5000);

        FailingEmitter badReplay = new FailingEmitter();
        badReplay.failNextSend();
        assertThat(writer.resume(active, badReplay, lastEventId)).isFalse();
        assertThat(active.isFinished()).isFalse();
        assertThat(active.getEmitter()).isSameAs(replacement);
        assertThat(fixture.registry.get(7L)).isSameAs(active);
        assertThat(subscription.disposeCalls()).isZero();
        assertThat(badReplay.isCompleted()).isFalse();
      } finally {
        writer.releaseHeartbeat.countDown();
        writer.releaseFailure.countDown();
        heartbeat.get(5, TimeUnit.SECONDS);
        heartbeatThread.join(5000);
        if (failedDelta != null) {
          failedDelta.get(5, TimeUnit.SECONDS);
          writeThread.join(5000);
        }
      }

      assertThat(failedDelta.get(5, TimeUnit.SECONDS)).isFalse();
      assertThat(active.isFinished()).isTrue();
      assertThat(fixture.registry.get(7L)).isNull();
      assertThat(subscription.disposeCalls()).isEqualTo(1);
      assertThat(ids(active.getEventBuffer().eventsAfter(lastEventId)))
          .containsExactlyElementsOf(expected);

      RecordingEmitter terminal = new RecordingEmitter();
      assertThat(writer.resume(active, terminal, lastEventId)).isTrue();
      assertThat(terminal.ids()).containsExactlyElementsOf(expected);
      assertThat(terminal.isCompleted()).isTrue();
      assertThat(subscription.disposeCalls()).isEqualTo(1);
    } finally {
      fixture.close();
    }
  }

  private static void assertRetiredHeartbeatPreservesWindow(boolean byteLimited) throws Exception {
    PausingWriter writer = new PausingWriter();
    Fixture fixture = new Fixture(writer);
    try {
      FailingEmitter original = new FailingEmitter();
      FailingEmitter replacement = new FailingEmitter();
      CountingDisposable subscription = new CountingDisposable();
      AiStreamRegistry.ActiveStream active = fixture.active(original, subscription);
      if (byteLimited) {
        for (int i = 0; i < 5; i++) {
          assertThat(
                  fixture.finalizer.sendBufferedEvent(
                      active, "delta", writer.toDeltaJson("x".repeat(60_000))))
              .isTrue();
        }
      } else {
        for (int i = 0; i < 1000; i++) {
          assertThat(
                  fixture.finalizer.sendBufferedEvent(
                      active, "delta", writer.toDeltaJson("窗口" + i)))
              .isTrue();
        }
      }
      String lastEventId = "gen-7:1";
      List<String> expected = ids(active.getEventBuffer().eventsAfter(lastEventId));
      assertThat(expected).hasSize(byteLimited ? 4 : 1000);
      assertThat(expected.getFirst()).isEqualTo(byteLimited ? "gen-7:3" : "gen-7:2");

      original.failNextSend();
      writer.armHeartbeatPause();
      FutureTask<Void> heartbeat =
          new FutureTask<>(
              () -> {
                fixture.finalizer.sendHeartbeat(active);
                return null;
              });
      Thread heartbeatThread = start(heartbeat, "retired-heartbeat-before-current-delta");
      FutureTask<Boolean> failedDelta = null;
      Thread writeThread = null;
      try {
        assertThat(writer.heartbeatReturned.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(active.isFinished()).isFalse();
        assertThat(active.getEmitter()).isSameAs(original);
        assertThat(subscription.disposeCalls()).isZero();

        assertThat(writer.resume(active, replacement, lastEventId)).isTrue();
        assertThat(active.getEmitter()).isSameAs(replacement);
        assertThat(active.isFinished()).isFalse();
        assertThat(subscription.disposeCalls()).isZero();

        replacement.failNextSend();
        failedDelta =
            new FutureTask<>(
                () ->
                    fixture.finalizer.sendBufferedEvent(
                        active,
                        "delta",
                        writer.toDeltaJson(byteLimited ? "x".repeat(120_000) : "当前连接失败帧")));
        writeThread = start(failedDelta, "current-delta-before-retired-guard");
        assertThat(writer.failureReturned.await(5, TimeUnit.SECONDS)).isTrue();

        writer.releaseHeartbeat.countDown();
        heartbeat.get(5, TimeUnit.SECONDS);
        heartbeatThread.join(5000);

        assertThat(active.isFinished()).isFalse();
        assertThat(active.getEmitter()).isSameAs(replacement);
        assertThat(fixture.registry.get(7L)).isSameAs(active);
        assertThat(subscription.disposeCalls()).isZero();
      } finally {
        writer.releaseHeartbeat.countDown();
        writer.releaseFailure.countDown();
        heartbeat.get(5, TimeUnit.SECONDS);
        heartbeatThread.join(5000);
        if (failedDelta != null) {
          failedDelta.get(5, TimeUnit.SECONDS);
          writeThread.join(5000);
        }
      }

      assertThat(failedDelta.get(5, TimeUnit.SECONDS)).isFalse();
      assertThat(active.isFinished()).isTrue();
      assertThat(fixture.registry.get(7L)).isNull();
      assertThat(fixture.registry.getByGenerationId("gen-7")).isSameAs(active);
      assertThat(subscription.disposeCalls()).isEqualTo(1);
      assertThat(active.getEmitter()).isSameAs(replacement);

      RecordingEmitter terminal = new RecordingEmitter();
      assertThat(writer.resume(active, terminal, lastEventId)).isTrue();
      assertThat(terminal.ids()).containsExactlyElementsOf(expected);
      assertThat(terminal.isCompleted()).isTrue();
      assertThat(subscription.disposeCalls()).isEqualTo(1);
    } finally {
      fixture.close();
    }
  }

  @Test
  void finishStreamNormally_thinkingFinishedWriteFailureCleansUpOnceAndKeepsReplayWindow() {
    Fixture fixture = new Fixture(new AiChatSseEventWriter());
    try {
      FailingEmitter original = new FailingEmitter();
      CountingDisposable subscription = new CountingDisposable();
      AiStreamRegistry.ActiveStream active =
          fixture.active(original, subscription, true, new AiReferenceCollector());
      for (int i = 0; i < 1000; i++) {
        assertThat(
                fixture.finalizer.sendBufferedEvent(
                    active, "delta", fixture.writer.toDeltaJson("窗口" + i)))
            .isTrue();
      }
      String lastEventId = "gen-7:1";
      List<String> expected = ids(active.getEventBuffer().eventsAfter(lastEventId));
      assertThat(expected).hasSize(1000).first().isEqualTo("gen-7:2");
      original.failNextSend();

      fixture.finalizer.finishStreamNormally(
          active, active.getContext(), "test-model", new Usage[] {null}, new AtomicBoolean(false));

      assertThat(active.isFinished()).isTrue();
      assertThat(active.isCompleted()).isTrue();
      assertThat(fixture.registry.get(7L)).isNull();
      assertThat(fixture.registry.getByGenerationId("gen-7")).isSameAs(active);
      assertThat(subscription.disposeCalls()).isEqualTo(1);
      verify(fixture.store, never()).complete(any(), any(), any(), any());
      assertThat(ids(active.getEventBuffer().eventsAfter(lastEventId)))
          .containsExactlyElementsOf(expected);

      RecordingEmitter terminal = new RecordingEmitter();
      assertThat(fixture.writer.resume(active, terminal, lastEventId)).isTrue();
      assertThat(terminal.ids()).containsExactlyElementsOf(expected);
      assertThat(terminal.frames).noneMatch(frame -> frame.contains("\"finished\":true"));
      assertThat(terminal.isCompleted()).isTrue();

      AiStreamRegistry.ActiveStream newer =
          new AiStreamRegistry.ActiveStream(7L, new RecordingEmitter(), "gen-new");
      fixture.registry.register(7L, newer);
      fixture.finalizer.finishStreamNormally(
          active, active.getContext(), "test-model", new Usage[] {null}, new AtomicBoolean(false));
      fixture.errorRecovery.cleanup(active, "onCompletion");
      fixture.errorRecovery.cancel(active, 7L);
      fixture.finalizer.sendHeartbeat(active);
      assertThat(subscription.disposeCalls()).isEqualTo(1);
      assertThat(fixture.registry.get(7L)).isSameAs(newer);
    } finally {
      fixture.close();
    }
  }

  @Test
  void finishStreamNormally_referencesWriteFailureCleansUpOnceAndKeepsReplayWindow() {
    Fixture fixture = new Fixture(new AiChatSseEventWriter());
    try {
      FailingEmitter original = new FailingEmitter();
      CountingDisposable subscription = new CountingDisposable();
      AiReferenceCollector references =
          new AiReferenceCollector() {
            @Override
            public List<Reference> getReferences() {
              return List.of(new Reference("customer", 99L, "合成引用"));
            }
          };
      AiStreamRegistry.ActiveStream active =
          fixture.active(original, subscription, false, references);
      for (int i = 0; i < 1000; i++) {
        assertThat(
                fixture.finalizer.sendBufferedEvent(
                    active, "delta", fixture.writer.toDeltaJson("窗口" + i)))
            .isTrue();
      }
      String lastEventId = "gen-7:1";
      List<String> expected = ids(active.getEventBuffer().eventsAfter(lastEventId));
      assertThat(expected).hasSize(1000).first().isEqualTo("gen-7:2");
      original.failNextSend();

      fixture.finalizer.finishStreamNormally(
          active, active.getContext(), "test-model", new Usage[] {null}, new AtomicBoolean(false));

      assertThat(active.isFinished()).isTrue();
      assertThat(active.isCompleted()).isTrue();
      assertThat(fixture.registry.get(7L)).isNull();
      assertThat(fixture.registry.getByGenerationId("gen-7")).isSameAs(active);
      assertThat(subscription.disposeCalls()).isEqualTo(1);
      verify(fixture.store, never()).complete(any(), any(), any(), any());
      assertThat(ids(active.getEventBuffer().eventsAfter(lastEventId)))
          .containsExactlyElementsOf(expected);

      RecordingEmitter terminal = new RecordingEmitter();
      assertThat(fixture.writer.resume(active, terminal, lastEventId)).isTrue();
      assertThat(terminal.ids()).containsExactlyElementsOf(expected);
      assertThat(terminal.frames).noneMatch(frame -> frame.contains("合成引用"));
      assertThat(terminal.isCompleted()).isTrue();

      AiStreamRegistry.ActiveStream newer =
          new AiStreamRegistry.ActiveStream(7L, new RecordingEmitter(), "gen-new");
      fixture.registry.register(7L, newer);
      fixture.finalizer.finishStreamNormally(
          active, active.getContext(), "test-model", new Usage[] {null}, new AtomicBoolean(false));
      fixture.errorRecovery.cleanup(active, "onTimeout");
      fixture.errorRecovery.cancel(active, 7L);
      assertThat(subscription.disposeCalls()).isEqualTo(1);
      assertThat(fixture.registry.get(7L)).isSameAs(newer);
    } finally {
      fixture.close();
    }
  }

  @Test
  void finishStreamNormally_doneWriteFailureDisposesOnceAndRemovesOnlyCurrentStream() {
    Fixture fixture = new Fixture(new AiChatSseEventWriter());
    try {
      FailingEmitter original = new FailingEmitter();
      CountingDisposable subscription = new CountingDisposable();
      AiStreamRegistry.ActiveStream active =
          fixture.active(original, subscription, false, new AiReferenceCollector());
      for (int i = 0; i < 1000; i++) {
        assertThat(
                fixture.finalizer.sendBufferedEvent(
                    active, "delta", fixture.writer.toDeltaJson("窗口" + i)))
            .isTrue();
      }
      active.getPartialAnswer().append("回答正文");
      String lastEventId = "gen-7:1";
      List<String> expected = ids(active.getEventBuffer().eventsAfter(lastEventId));
      assertThat(expected).hasSize(1000).first().isEqualTo("gen-7:2");
      original.failNextSend();

      fixture.finalizer.finishStreamNormally(
          active, active.getContext(), "test-model", new Usage[] {null}, new AtomicBoolean(false));

      assertThat(active.isFinished()).isTrue();
      assertThat(active.isCompleted()).isTrue();
      assertThat(fixture.registry.get(7L)).isNull();
      assertThat(subscription.disposeCalls()).isEqualTo(1);
      assertThat(original.isCompleted()).isFalse();
      assertThat(fixture.meters.find("ai.chat.stream.completed").counter()).isNull();
      verify(fixture.store, times(1)).complete(eq(70L), eq("回答正文"), anyString(), eq(0));
      assertThat(ids(active.getEventBuffer().eventsAfter(lastEventId)))
          .containsExactlyElementsOf(expected);

      RecordingEmitter terminal = new RecordingEmitter();
      assertThat(fixture.writer.resume(active, terminal, lastEventId)).isTrue();
      assertThat(terminal.ids()).containsExactlyElementsOf(expected);
      assertThat(terminal.isCompleted()).isTrue();

      AiStreamRegistry.ActiveStream newer =
          new AiStreamRegistry.ActiveStream(7L, new RecordingEmitter(), "gen-new");
      fixture.registry.register(7L, newer);
      fixture.finalizer.finishStreamNormally(
          active, active.getContext(), "test-model", new Usage[] {null}, new AtomicBoolean(false));
      fixture.errorRecovery.cleanup(active, "onError");
      assertThat(subscription.disposeCalls()).isEqualTo(1);
      assertThat(fixture.registry.get(7L)).isSameAs(newer);
    } finally {
      fixture.close();
    }
  }

  @Test
  void finishStreamNormally_normalCompletionAfterRetiredFailureKeepsWindowAndDoesNotDispose()
      throws Exception {
    PausingWriter writer = new PausingWriter();
    Fixture fixture = new Fixture(writer);
    try {
      FailingEmitter original = new FailingEmitter();
      RecordingEmitter replacement = new RecordingEmitter();
      CountingDisposable subscription = new CountingDisposable();
      AiReferenceCollector references =
          new AiReferenceCollector() {
            @Override
            public List<Reference> getReferences() {
              return List.of(new Reference("customer", 99L, "合成引用"));
            }
          };
      AiStreamRegistry.ActiveStream active =
          fixture.active(original, subscription, true, references);
      assertThat(fixture.finalizer.sendBufferedEvent(active, "delta", writer.toDeltaJson("正文")))
          .isTrue();
      active.getPartialAnswer().append("正文");

      original.failNextSend();
      writer.armHeartbeatPause();
      FutureTask<Void> heartbeat =
          new FutureTask<>(
              () -> {
                fixture.finalizer.sendHeartbeat(active);
                return null;
              });
      Thread heartbeatThread = start(heartbeat, "retired-heartbeat-before-normal-finish");
      try {
        assertThat(writer.heartbeatReturned.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(writer.resume(active, replacement, "gen-7:0")).isTrue();
        assertThat(active.getEmitter()).isSameAs(replacement);

        fixture.finalizer.finishStreamNormally(
            active,
            active.getContext(),
            "test-model",
            new Usage[] {null},
            new AtomicBoolean(false));

        assertThat(active.isFinished()).isTrue();
        assertThat(active.isCompleted()).isTrue();
        assertThat(fixture.registry.get(7L)).isNull();
        assertThat(replacement.isCompleted()).isTrue();
        assertThat(subscription.disposeCalls()).isZero();

        AiStreamRegistry.ActiveStream newer =
            new AiStreamRegistry.ActiveStream(7L, new RecordingEmitter(), "gen-new");
        fixture.registry.register(7L, newer);

        writer.releaseHeartbeat.countDown();
        heartbeat.get(5, TimeUnit.SECONDS);
        heartbeatThread.join(5000);

        fixture.finalizer.finishStreamNormally(
            active,
            active.getContext(),
            "test-model",
            new Usage[] {null},
            new AtomicBoolean(false));
        fixture.errorRecovery.cleanup(active, "onCompletion");

        assertThat(subscription.disposeCalls()).isZero();
        assertThat(fixture.registry.get(7L)).isSameAs(newer);
        assertThat(ids(active.getEventBuffer().eventsAfter("gen-7:0")))
            .containsExactly("gen-7:1", "gen-7:2", "gen-7:3", "gen-7:4", "gen-7:5");
        assertThat(replacement.ids())
            .containsExactly("gen-7:1", "gen-7:2", "gen-7:3", "gen-7:4", "gen-7:5");
        verify(fixture.store, times(1)).complete(eq(70L), eq("正文"), anyString(), eq(0));
      } finally {
        writer.releaseHeartbeat.countDown();
        heartbeat.get(5, TimeUnit.SECONDS);
        heartbeatThread.join(5000);
      }
    } finally {
      fixture.close();
    }
  }

  @Test
  void finishStreamNormally_finalEventFailureWithRetiredHeartbeatKeepsWindowAndCleansOnce()
      throws Exception {
    PausingWriter writer = new PausingWriter();
    Fixture fixture = new Fixture(writer);
    try {
      FailingEmitter original = new FailingEmitter();
      FailingEmitter replacement = new FailingEmitter();
      CountingDisposable subscription = new CountingDisposable();
      AiReferenceCollector references =
          new AiReferenceCollector() {
            @Override
            public List<Reference> getReferences() {
              return List.of(new Reference("customer", 99L, "合成引用"));
            }
          };
      AiStreamRegistry.ActiveStream active =
          fixture.active(original, subscription, false, references);
      for (int i = 0; i < 1000; i++) {
        assertThat(
                fixture.finalizer.sendBufferedEvent(active, "delta", writer.toDeltaJson("窗口" + i)))
            .isTrue();
      }
      String lastEventId = "gen-7:1";
      List<String> expected = ids(active.getEventBuffer().eventsAfter(lastEventId));
      assertThat(expected).hasSize(1000).first().isEqualTo("gen-7:2");

      original.failNextSend();
      writer.armHeartbeatPause();
      FutureTask<Void> heartbeat =
          new FutureTask<>(
              () -> {
                fixture.finalizer.sendHeartbeat(active);
                return null;
              });
      Thread heartbeatThread = start(heartbeat, "retired-heartbeat-before-final-failure");
      try {
        assertThat(writer.heartbeatReturned.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(writer.resume(active, replacement, lastEventId)).isTrue();
        assertThat(active.getEmitter()).isSameAs(replacement);

        writer.releaseFailure.countDown();
        replacement.failNextSend();
        fixture.finalizer.finishStreamNormally(
            active,
            active.getContext(),
            "test-model",
            new Usage[] {null},
            new AtomicBoolean(false));

        assertThat(active.isFinished()).isTrue();
        assertThat(active.isCompleted()).isTrue();
        assertThat(fixture.registry.get(7L)).isNull();
        assertThat(subscription.disposeCalls()).isEqualTo(1);

        AiStreamRegistry.ActiveStream newer =
            new AiStreamRegistry.ActiveStream(7L, new RecordingEmitter(), "gen-new");
        fixture.registry.register(7L, newer);

        writer.releaseHeartbeat.countDown();
        heartbeat.get(5, TimeUnit.SECONDS);
        heartbeatThread.join(5000);

        fixture.finalizer.finishStreamNormally(
            active,
            active.getContext(),
            "test-model",
            new Usage[] {null},
            new AtomicBoolean(false));
        fixture.errorRecovery.cleanup(active, "onCompletion");

        assertThat(subscription.disposeCalls()).isEqualTo(1);
        assertThat(fixture.registry.get(7L)).isSameAs(newer);
        assertThat(ids(active.getEventBuffer().eventsAfter(lastEventId)))
            .containsExactlyElementsOf(expected);

        RecordingEmitter terminal = new RecordingEmitter();
        assertThat(writer.resume(active, terminal, lastEventId)).isTrue();
        assertThat(terminal.ids()).containsExactlyElementsOf(expected);
        assertThat(terminal.isCompleted()).isTrue();
      } finally {
        writer.releaseHeartbeat.countDown();
        heartbeat.get(5, TimeUnit.SECONDS);
        heartbeatThread.join(5000);
      }
    } finally {
      fixture.close();
    }
  }

  private static List<String> ids(List<AiSseEventBuffer.BufferedEvent> events) {
    return events.stream().map(AiSseEventBuffer.BufferedEvent::eventId).toList();
  }

  private static <T> Thread start(FutureTask<T> task, String name) {
    Thread thread = new Thread(task, name);
    thread.setDaemon(true);
    thread.start();
    return thread;
  }

  private static final class Fixture {
    private final AiStreamRegistry registry = new AiStreamRegistry();
    private final AiChatSseEventWriter writer;
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final AiAssistantMessageStore store = mock(AiAssistantMessageStore.class);
    private final AiChatStreamFinalizer finalizer;
    private final AiChatStreamErrorRecovery errorRecovery;

    private Fixture(AiChatSseEventWriter writer) {
      this.writer = writer;
      when(store.complete(any(Long.class), anyString(), anyString(), any(Integer.class)))
          .thenReturn(true);
      AiChatMetrics metrics = new AiChatMetrics(meters, registry);
      AiChatPromptService promptService = mock(AiChatPromptService.class);
      when(promptService.getPromptVersion()).thenReturn("test-version");
      when(promptService.getPromptSource()).thenReturn(AiChatPromptService.PromptSource.FALLBACK);
      finalizer =
          new AiChatStreamFinalizer(
              writer,
              store,
              registry,
              metrics,
              promptService,
              () -> null,
              () -> null,
              "test-model");
      AiProperties properties = new AiProperties();
      properties.setHeartbeatEnabled(false);
      properties.setFallbackModel("");
      errorRecovery =
          new AiChatStreamErrorRecovery(
              finalizer, properties, registry, metrics, (stream, ctx) -> {});
    }

    private AiStreamRegistry.ActiveStream active(
        RecordingEmitter emitter, Disposable subscription) {
      return active(emitter, subscription, false, new AiReferenceCollector());
    }

    private AiStreamRegistry.ActiveStream active(
        RecordingEmitter emitter,
        Disposable subscription,
        boolean thinking,
        AiReferenceCollector references) {
      AiStreamRegistry.ActiveStream active =
          new AiStreamRegistry.ActiveStream(7L, emitter, "gen-7");
      active.setAssistantMessageId(70L);
      active.setContext(
          new AiChatStreamContext(
              7L,
              emitter,
              List.of(),
              List.of(),
              null,
              false,
              thinking,
              0,
              System.currentTimeMillis(),
              new AtomicInteger(0),
              references,
              null));
      active.setSubscription(subscription);
      registry.register(7L, active);
      writer.sendBufferedEvent(active, "start", writer.toStartJson("7", 70L, "gen-7"));
      return active;
    }

    private void close() {
      meters.close();
    }
  }

  private static class RecordingEmitter extends SseEmitter {
    final List<String> frames = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final AtomicBoolean completed = new AtomicBoolean();
    private final AtomicInteger completeCalls = new AtomicInteger();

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
      completeCalls.incrementAndGet();
      super.complete();
    }

    boolean isCompleted() {
      return completed.get();
    }

    private List<String> ids() {
      return frames.stream()
          .map(RecordingEmitter::eventId)
          .filter(java.util.Objects::nonNull)
          .toList();
    }

    static String render(SseEventBuilder event) {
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
    private boolean failedSend;

    private void failNextSend() {
      failNextSends.incrementAndGet();
    }

    @Override
    public void send(SseEventBuilder event) throws IOException {
      if (failNextSends.getAndUpdate(value -> Math.max(0, value - 1)) > 0) {
        failedSend = true;
        frames.add(render(event));
        throw new IOException("test: current emitter write failed");
      }
      super.send(event);
    }
  }

  private static final class PausingHeartbeatEmitter extends RecordingEmitter {
    private final CountDownLatch entered = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final AtomicBoolean pause = new AtomicBoolean();
    private boolean failedSend;

    private void armPause() {
      pause.set(true);
    }

    @Override
    public void send(SseEventBuilder event) throws IOException {
      if (pause.getAndSet(false)) {
        entered.countDown();
        try {
          if (!release.await(5, TimeUnit.SECONDS)) {
            throw new AssertionError("test did not release paused heartbeat");
          }
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw new AssertionError(interrupted);
        }
        failedSend = true;
        throw new IllegalStateException("ResponseBodyEmitter has already completed");
      }
      super.send(event);
    }
  }

  private static final class PausingWriter extends AiChatSseEventWriter {
    private final CountDownLatch failureReturned = new CountDownLatch(1);
    private final CountDownLatch releaseFailure = new CountDownLatch(1);
    private final CountDownLatch heartbeatReturned = new CountDownLatch(1);
    private final CountDownLatch releaseHeartbeat = new CountDownLatch(1);
    private final AtomicBoolean pauseHeartbeat = new AtomicBoolean();

    private void armHeartbeatPause() {
      pauseHeartbeat.set(true);
    }

    @Override
    public boolean sendHeartbeat(SseEmitter emitter) {
      boolean sent = super.sendHeartbeat(emitter);
      if (!sent && pauseHeartbeat.getAndSet(false)) {
        heartbeatReturned.countDown();
        try {
          if (!releaseHeartbeat.await(5, TimeUnit.SECONDS)) {
            throw new AssertionError("test did not release failed heartbeat");
          }
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw new AssertionError(interrupted);
        }
      }
      return sent;
    }

    @Override
    public boolean sendBufferedEvent(
        AiStreamRegistry.ActiveStream activeStream, String event, String data) {
      boolean sent = super.sendBufferedEvent(activeStream, event, data);
      if (!sent) {
        failureReturned.countDown();
        try {
          if (!releaseFailure.await(5, TimeUnit.SECONDS)) {
            throw new AssertionError("test did not release failed delta");
          }
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw new AssertionError(interrupted);
        }
      }
      return sent;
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
