package com.slz.crm.server.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.slz.crm.common.enumeration.DataScopeLevel;
import com.slz.crm.platform.contract.UserContext;
import com.slz.crm.platform.contract.UserContextHolder;
import com.slz.crm.platform.trace.AsyncContextDecoratorConfig;
import com.slz.crm.server.properties.AiProperties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/** AI 聊天线程池必须通过提交时快照传播 UserContext，并在复用线程上恢复上一状态。 */
class AiChatExecutorContextPropagationTest {

  @AfterEach
  void clearCallerContext() {
    UserContextHolder.clear();
  }

  @Test
  void reusedChatWorkerSeesCapturedIdentityAndNeverPreviousUsersIdentity() throws Exception {
    AiProperties properties = new AiProperties();
    properties.getThreadPool().getChat().setCoreSize(1);
    properties.getThreadPool().getChat().setMaxSize(1);
    properties.getThreadPool().getChat().setQueueCapacity(4);
    UserContext first = new UserContext(101L, 3L, 7L, DataScopeLevel.NONE, "甲");
    UserContext second = new UserContext(202L, 4L, 8L, DataScopeLevel.NONE, "乙");

    try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
      context.registerBean(AiProperties.class, () -> properties);
      context.register(AiThreadPoolConfig.class, AsyncContextDecoratorConfig.class);
      context.refresh();
      Executor executor = context.getBean("aiChatExecutor", Executor.class);

      UserContextHolder.set(first);
      Observed observedFirst = submit(executor);
      UserContextHolder.set(second);
      Observed observedSecond = submit(executor);
      UserContextHolder.clear();
      Observed observedNoIdentity = submit(executor);

      assertThat(observedFirst.user()).isEqualTo(first);
      assertThat(observedSecond.user()).isEqualTo(second);
      assertThat(observedSecond.threadId()).isEqualTo(observedFirst.threadId());
      assertThat(observedNoIdentity.threadId()).isEqualTo(observedFirst.threadId());
      assertThat(observedNoIdentity.user()).isNull();
    }
  }

  private Observed submit(Executor executor) throws Exception {
    CompletableFuture<Observed> result = new CompletableFuture<>();
    executor.execute(
        () ->
            result.complete(
                new Observed(Thread.currentThread().getId(), UserContextHolder.current())));
    return result.get(5, TimeUnit.SECONDS);
  }

  private record Observed(long threadId, UserContext user) {}
}
