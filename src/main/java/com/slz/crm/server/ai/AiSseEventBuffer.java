package com.slz.crm.server.ai;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * SSE 业务事件有界缓冲。
 *
 * <p>断线续传只重放已成功发出的业务事件；心跳注释帧不进入缓冲。
 *
 * <p>发送失败的业务帧先以待判定状态占用 generation 的事件序号，不参与容量淘汰；续传先接管时按 Last-Event-ID
 * 与已交付事件一并重放并提交，当前连接先认领终态时直接移除，不挤掉仍在窗口内的旧事件。
 */
final class AiSseEventBuffer {

  /** 默认事件条数上限，防止长回答或异常刷屏拖垮内存。 */
  private static final int MAX_EVENTS = 1000;

  /** 默认缓冲字节上限，与条数上限共同约束极端大 payload。 */
  private static final int MAX_BYTES = 256 * 1024;

  private final String generationId;
  private final ArrayDeque<Entry> events = new ArrayDeque<>();
  private int committedEvents;
  private int committedBytes;
  private final AtomicLong sequence = new AtomicLong();

  AiSseEventBuffer(String generationId) {
    this.generationId = generationId;
  }

  /**
   * 分配 generation 内单调递增事件号。
   *
   * @return SSE id，格式 {@code <generationId>:<seq>}
   */
  synchronized String nextEventId() {
    return generationId + ":" + sequence.incrementAndGet();
  }

  /**
   * 追加已成功发送的事件；超限时先淘汰最旧已提交业务事件。
   *
   * @param eventId SSE id
   * @param eventName 事件名
   * @param data JSON 文本
   */
  synchronized void append(String eventId, String eventName, String data) {
    BufferedEvent event = new BufferedEvent(eventId, eventName, data);
    events.addLast(new Entry(event, false));
    committedEvents++;
    committedBytes += event.sizeBytes();
    trimCommitted();
  }

  /** 暂存发送失败的业务帧；它不参与容量淘汰，等待终态认领或续传接管裁决。 */
  synchronized void appendPendingFailure(String eventId, String eventName, String data) {
    events.addLast(new Entry(new BufferedEvent(eventId, eventName, data), true));
  }

  /** 续传已先接管：失败帧成为正常缓冲事件，并立即执行既有容量淘汰。 */
  synchronized void commitPendingFailures() {
    boolean changed = false;
    for (Entry entry : events) {
      if (entry.pendingFailure) {
        entry.pendingFailure = false;
        committedEvents++;
        committedBytes += entry.event.sizeBytes();
        changed = true;
      }
    }
    if (changed) {
      trimCommitted();
    }
  }

  /** 终态已由当前连接认领：丢弃仍待判定的失败帧，不进入重放窗口。 */
  synchronized void discardPendingFailures() {
    events.removeIf(entry -> entry.pendingFailure);
  }

  /** 当前连接已被认领终态时，移除仅因发送失败而暂存的未交付事件。 */
  synchronized void remove(String eventId) {
    if (eventId == null) {
      return;
    }
    for (Iterator<Entry> iterator = events.iterator(); iterator.hasNext(); ) {
      Entry entry = iterator.next();
      if (entry.event.eventId().equals(eventId)) {
        if (!entry.pendingFailure) {
          committedEvents--;
          committedBytes -= entry.event.sizeBytes();
        }
        iterator.remove();
      }
    }
  }

  /**
   * 重放指定事件之后的所有缓冲事件。
   *
   * <p>存在待判定失败帧时，返回包含失败帧且仍满足条数/字节上限的窗口快照，不改动已提交的历史。
   *
   * @param lastEventId 客户端最后收到的事件 id；null 表示从重放点开始
   * @return 有序事件快照
   */
  synchronized List<BufferedEvent> eventsAfter(String lastEventId) {
    long lastSeq = parseSequence(lastEventId);
    List<BufferedEvent> result = new ArrayList<>();
    for (Entry entry : replayWindow()) {
      if (parseSequence(entry.event.eventId()) > lastSeq) {
        result.add(entry.event);
      }
    }
    return List.copyOf(result);
  }

  /**
   * @return 最新事件 id；缓冲为空返回 null
   */
  synchronized String lastEventId() {
    return events.isEmpty() ? null : events.peekLast().event.eventId();
  }

  private void trimCommitted() {
    while (committedEvents > MAX_EVENTS || committedBytes > MAX_BYTES) {
      Entry removed = pollOldestCommitted();
      if (removed == null) {
        break;
      }
      committedBytes -= removed.event.sizeBytes();
    }
  }

  private Entry pollOldestCommitted() {
    Entry removed = null;
    Iterator<Entry> iterator = events.iterator();
    while (removed == null && iterator.hasNext()) {
      Entry entry = iterator.next();
      if (!entry.pendingFailure) {
        iterator.remove();
        committedEvents--;
        removed = entry;
      }
    }
    return removed;
  }

  /** 构造重放快照：在已提交事件基础上并入待判定失败帧，并按既有上限从最旧事件开始裁剪。裁剪只作用于快照， 当前连接先认领终态时已提交历史不受影响。 */
  private List<Entry> replayWindow() {
    List<Entry> window = new ArrayList<>(events);
    int bytes = 0;
    for (Entry entry : window) {
      bytes += entry.event.sizeBytes();
    }
    while (window.size() > MAX_EVENTS || bytes > MAX_BYTES) {
      Entry removed = window.remove(0);
      bytes -= removed.event.sizeBytes();
    }
    return window;
  }

  /** 只接受当前 generation 的事件 id，避免跨 generation 误续传。 */
  private long parseSequence(String eventId) {
    long result;
    if (eventId == null || eventId.isBlank()) {
      result = 0L;
    } else {
      String prefix = generationId + ":";
      if (!eventId.startsWith(prefix)) {
        result = 0L;
      } else {
        try {
          result = Long.parseLong(eventId.substring(prefix.length()));
        } catch (NumberFormatException ignored) {
          result = 0L;
        }
      }
    }
    return result;
  }

  /** 缓冲事件不可变快照。 */
  record BufferedEvent(String eventId, String eventName, String data) {
    private int sizeBytes() {
      return eventId.length() + eventName.length() + (data == null ? 0 : data.length());
    }
  }

  /** 有序缓冲条目；pendingFailure 表示发送失败但尚未裁决归属的业务帧。 */
  private static final class Entry {
    private final BufferedEvent event;
    private boolean pendingFailure;

    private Entry(BufferedEvent event, boolean pendingFailure) {
      this.event = event;
      this.pendingFailure = pendingFailure;
    }
  }
}
