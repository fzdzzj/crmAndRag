package com.slz.crm.server.ai;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 满缓冲下失败帧与重放窗口的条数/字节上限行为。 */
class AiSseEventBufferReplayWindowTest {

  @Test
  void normalAppendStillEvictsOldestAtCountAndByteLimits() {
    AiSseEventBuffer count = new AiSseEventBuffer("gen");
    for (int i = 1; i <= 1002; i++) {
      count.append("gen:" + i, "delta", "x");
    }
    assertThat(ids(count, null)).hasSize(1000).first().isEqualTo("gen:3");

    AiSseEventBuffer bytes = new AiSseEventBuffer("gen");
    for (int i = 1; i <= 4; i++) {
      bytes.append("gen:" + i, "delta", "x".repeat(65_526));
    }
    assertThat(ids(bytes, null)).hasSize(4);
    bytes.append("gen:5", "delta", "x");
    assertThat(ids(bytes, null)).containsExactly("gen:2", "gen:3", "gen:4", "gen:5");
  }

  @Test
  void pendingFailureNearAndAtCountLimitDoesNotEvictRetainedEvents() {
    for (int retained : new int[] {999, 1000}) {
      AiSseEventBuffer buffer = new AiSseEventBuffer("gen");
      for (int i = 1; i <= retained; i++) {
        buffer.append("gen:" + i, "delta", "x");
      }
      List<String> before = ids(buffer, null);
      assertThat(before).hasSize(retained);

      buffer.appendPendingFailure("gen:" + (retained + 1), "delta", "失败帧");

      List<String> view = ids(buffer, null);
      assertThat(view).last().isEqualTo("gen:" + (retained + 1));
      assertThat(view).hasSize(Math.min(retained + 1, 1000));
      assertThat(ids(buffer, "gen:" + retained)).containsExactly("gen:" + (retained + 1));
      buffer.remove("gen:" + (retained + 1));
      assertThat(ids(buffer, null)).containsExactlyElementsOf(before);
    }
  }

  @Test
  void pendingFailureNearAndAtByteLimitDoesNotEvictRetainedEvents() {
    for (int payload : new int[] {60_000, 65_512}) {
      AiSseEventBuffer buffer = new AiSseEventBuffer("gen");
      for (int i = 1; i <= 4; i++) {
        buffer.append("gen:" + i, "delta", "x".repeat(payload));
      }
      assertThat(ids(buffer, null)).containsExactly("gen:1", "gen:2", "gen:3", "gen:4");

      buffer.appendPendingFailure("gen:5", "delta", "y".repeat(120_000));

      List<AiSseEventBuffer.BufferedEvent> view = buffer.eventsAfter(null);
      assertThat(view)
          .extracting(AiSseEventBuffer.BufferedEvent::eventId)
          .containsExactly("gen:3", "gen:4", "gen:5");
      assertThat(view.stream().mapToInt(AiSseEventBufferReplayWindowTest::size).sum())
          .isLessThanOrEqualTo(256 * 1024);
      assertThat(ids(buffer, "gen:4")).containsExactly("gen:5");
      buffer.remove("gen:5");
      assertThat(ids(buffer, null)).containsExactly("gen:1", "gen:2", "gen:3", "gen:4");
    }
  }

  @Test
  void commitPendingFailureAppliesNormalEvictionAndKeepsOrder() {
    AiSseEventBuffer buffer = new AiSseEventBuffer("gen");
    for (int i = 1; i <= 4; i++) {
      buffer.append("gen:" + i, "delta", "x".repeat(65_512));
    }
    buffer.appendPendingFailure("gen:5", "delta", "y".repeat(120_000));

    buffer.commitPendingFailures();

    assertThat(ids(buffer, null)).containsExactly("gen:3", "gen:4", "gen:5");
    buffer.append("gen:6", "delta", "z");
    assertThat(ids(buffer, null)).containsExactly("gen:3", "gen:4", "gen:5", "gen:6");
  }

  @Test
  void discardPendingFailuresLeavesCommittedWindowUntouched() {
    AiSseEventBuffer buffer = new AiSseEventBuffer("gen");
    for (int i = 1; i <= 1000; i++) {
      buffer.append("gen:" + i, "delta", "x");
    }
    buffer.appendPendingFailure("gen:1001", "delta", "失败帧");

    buffer.discardPendingFailures();

    assertThat(ids(buffer, null)).hasSize(1000).first().isEqualTo("gen:1");
    assertThat(buffer.lastEventId()).isEqualTo("gen:1000");
  }

  private static List<String> ids(AiSseEventBuffer buffer, String lastEventId) {
    return buffer.eventsAfter(lastEventId).stream()
        .map(AiSseEventBuffer.BufferedEvent::eventId)
        .toList();
  }

  private static int size(AiSseEventBuffer.BufferedEvent event) {
    return event.eventId().length() + event.eventName().length() + event.data().length();
  }
}
