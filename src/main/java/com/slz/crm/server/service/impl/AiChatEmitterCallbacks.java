package com.slz.crm.server.service.impl;

import com.slz.crm.server.ai.AiChatStreamLifecycle;
import com.slz.crm.server.ai.AiStreamRegistry;
import java.util.function.BiConsumer;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** 活跃流 emitter 生命周期回调绑定：只允许当前绑定的连接清理活跃流，续传替换后的旧连接回调必须忽略。 */
final class AiChatEmitterCallbacks {

  private AiChatEmitterCallbacks() {}

  static BiConsumer<AiStreamRegistry.ActiveStream, SseEmitter> binder(
      AiChatStreamLifecycle lifecycle) {
    return (activeStream, emitter) -> bind(activeStream, emitter, lifecycle);
  }

  static void bind(
      AiStreamRegistry.ActiveStream activeStream,
      SseEmitter emitter,
      AiChatStreamLifecycle lifecycle) {
    emitter.onCompletion(
        () -> cleanupIfCurrentEmitter(activeStream, emitter, lifecycle, "onCompletion"));
    emitter.onTimeout(() -> cleanupIfCurrentEmitter(activeStream, emitter, lifecycle, "onTimeout"));
    emitter.onError(error -> cleanupIfCurrentEmitter(activeStream, emitter, lifecycle, "onError"));
  }

  private static void cleanupIfCurrentEmitter(
      AiStreamRegistry.ActiveStream activeStream,
      SseEmitter emitter,
      AiChatStreamLifecycle lifecycle,
      String reason) {
    boolean claimed;
    synchronized (activeStream) {
      claimed = activeStream.getEmitter() == emitter && activeStream.tryMarkFinished();
    }
    if (claimed) {
      lifecycle.cleanupClaimed(activeStream, reason);
    }
  }
}
