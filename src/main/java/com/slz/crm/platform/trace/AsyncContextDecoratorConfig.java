package com.slz.crm.platform.trace;

import java.lang.reflect.Field;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/** 为未配置自定义装饰器的业务线程池自动补齐异步上下文装饰器，不覆盖已有实现。 */
@Configuration
public class AsyncContextDecoratorConfig {

  /** 通过 BeanPostProcessor 为所有 ThreadPoolTaskExecutor 自动挂载 MDC 上下文装饰器。 */
  @Bean
  public static BeanPostProcessor asyncContextDecoratorPostProcessor() {
    return new BeanPostProcessor() {
      @Override
      public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof ThreadPoolTaskExecutor executor && decoratorIsAbsent(executor)) {
          executor.setTaskDecorator(MdcTaskDecorator::wrap);
        }
        return bean;
      }
    };
  }

  private static boolean decoratorIsAbsent(ThreadPoolTaskExecutor executor) {
    boolean result = true;
    try {
      Field decoratorField = ThreadPoolTaskExecutor.class.getDeclaredField("taskDecorator");
      decoratorField.setAccessible(true);
      result = decoratorField.get(executor) == null;
    } catch (ReflectiveOperationException | SecurityException exception) {
      // Spring 版本变更时宁可保持业务装饰器原样，也不静默覆盖已有上下文语义。
      result = false;
    }
    return result;
  }
}
