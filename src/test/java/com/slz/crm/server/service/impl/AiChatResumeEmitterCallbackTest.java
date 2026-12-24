package com.slz.crm.server.service.impl;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.slz.crm.server.ai.AiChatStreamLifecycle;
import com.slz.crm.server.ai.AiStreamRegistry;
import java.io.IOException;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** 活跃续传替换 emitter 后，旧连接的完成/超时/错误回调不得清理新连接仍在使用的活跃流。 */
class AiChatResumeEmitterCallbackTest {

  @Test
  void staleEmitterCallbacksAreIgnoredWhileCurrentEmitterStillCleansUp() {
    AiChatServiceImpl service = new AiChatServiceImpl();
    AiChatStreamLifecycle lifecycle = mock(AiChatStreamLifecycle.class);
    ReflectionTestUtils.setField(service, "streamLifecycle", lifecycle);
    CapturingEmitter previous = new CapturingEmitter();
    CapturingEmitter current = new CapturingEmitter();
    AiStreamRegistry.ActiveStream active = new AiStreamRegistry.ActiveStream(7L, previous, "gen-7");

    ReflectionTestUtils.invokeMethod(service, "bindEmitterCallbacks", active, previous);
    active.attachResumeEmitter(current);
    ReflectionTestUtils.invokeMethod(service, "bindEmitterCallbacks", active, current);

    previous.completion.run();
    previous.timeout.run();
    previous.error.accept(new IOException("old connection completed"));
    verifyNoInteractions(lifecycle);

    current.completion.run();
    verify(lifecycle).cleanup(active, "onCompletion");
  }

  private static final class CapturingEmitter extends SseEmitter {
    private Runnable completion;
    private Runnable timeout;
    private Consumer<Throwable> error;

    @Override
    public void onCompletion(Runnable callback) {
      this.completion = callback;
      super.onCompletion(callback);
    }

    @Override
    public void onTimeout(Runnable callback) {
      this.timeout = callback;
      super.onTimeout(callback);
    }

    @Override
    public void onError(Consumer<Throwable> callback) {
      this.error = callback;
      super.onError(callback);
    }
  }
}
