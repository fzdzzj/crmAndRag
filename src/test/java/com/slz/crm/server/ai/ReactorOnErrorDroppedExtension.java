package com.slz.crm.server.ai;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import reactor.core.publisher.Hooks;

/**
 * Reactor {@code onErrorDropped} 捕获与 fail-fast 断言扩展：在 {@code @BeforeEach} 注册全局钩子并于
 * {@code @AfterEach} 断言零未处理异常后复位钩子，防止测试静默丢失响应式错误。
 */
public class ReactorOnErrorDroppedExtension implements BeforeEachCallback, AfterEachCallback {

  private static final ThreadLocal<List<Throwable>> CURRENT_ERRORS = new ThreadLocal<>();
  private final List<Throwable> droppedErrors = new CopyOnWriteArrayList<>();

  @Override
  public void beforeEach(ExtensionContext context) {
    droppedErrors.clear();
    CURRENT_ERRORS.set(droppedErrors);
    Hooks.onErrorDropped(droppedErrors::add);
  }

  @Override
  public void afterEach(ExtensionContext context) {
    try {
      if (!droppedErrors.isEmpty()) {
        StringBuilder sb = new StringBuilder();
        sb.append("Reactor 丢弃了未处理的异常（流末端必须在响应式链内吸收错误，零豁免，卡 P-e）。检测到 ")
            .append(droppedErrors.size())
            .append(" 个被丢弃的异常:\n");
        for (int i = 0; i < droppedErrors.size(); i++) {
          Throwable t = droppedErrors.get(i);
          sb.append("[")
              .append(i + 1)
              .append("] ")
              .append(t.getClass().getName())
              .append(": ")
              .append(t.getMessage())
              .append("\n");
        }
        Assertions.fail(sb.toString(), droppedErrors.get(0));
      }
    } finally {
      CURRENT_ERRORS.remove();
      Hooks.resetOnErrorDropped();
    }
  }

  public List<Throwable> getDroppedErrors() {
    return Collections.unmodifiableList(droppedErrors);
  }

  public static List<Throwable> getCapturedErrors() {
    List<Throwable> list = CURRENT_ERRORS.get();
    return list != null ? Collections.unmodifiableList(list) : Collections.emptyList();
  }
}
