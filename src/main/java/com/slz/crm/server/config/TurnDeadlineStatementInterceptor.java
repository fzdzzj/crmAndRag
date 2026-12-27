package com.slz.crm.server.config;

import com.slz.crm.platform.resilience.TurnExecutionDeadlineHolder;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.ResultHandler;
import org.springframework.stereotype.Component;

/**
 * MyBatis 查询超时下传与取消拦截器：当存在活动 {@link TurnExecutionDeadlineHolder} 作用域时， 把剩余总截止时间下传至 JDBC {@link
 * Statement#setQueryTimeout(int)}，并注册 {@link Statement#cancel()} 钩子以确保工具超时或流取消时底层 SQL 实际终止。
 */
@Component
@Intercepts({
  @Signature(
      type = StatementHandler.class,
      method = "prepare",
      args = {Connection.class, Integer.class}),
  @Signature(
      type = StatementHandler.class,
      method = "query",
      args = {Statement.class, ResultHandler.class}),
  @Signature(
      type = StatementHandler.class,
      method = "update",
      args = {Statement.class})
})
public class TurnDeadlineStatementInterceptor implements Interceptor {

  private final Map<Statement, Runnable> registeredHooks =
      Collections.synchronizedMap(new IdentityHashMap<>());

  @Override
  public Object intercept(Invocation invocation) throws Throwable {
    String methodName = invocation.getMethod().getName();
    Object result;
    if ("prepare".equals(methodName)) {
      result = handlePrepare(invocation);
    } else {
      result = handleExecute(invocation);
    }
    return result;
  }

  private Object handlePrepare(Invocation invocation) throws Throwable {
    Object prepared = invocation.proceed();
    Integer remainingSeconds = TurnExecutionDeadlineHolder.remainingSecondsCeil();
    if (remainingSeconds != null && prepared instanceof Statement statement) {
      applyTimeout(statement, remainingSeconds);
      Runnable hook =
          TurnExecutionDeadlineHolder.registerCancelHook(() -> cancelQuietly(statement));
      if (hook != null) {
        registeredHooks.put(statement, hook);
      }
    }
    return prepared;
  }

  private Object handleExecute(Invocation invocation) throws Throwable {
    Object[] args = invocation.getArgs();
    Statement statement =
        args != null && args.length > 0 && args[0] instanceof Statement s ? s : null;
    try {
      return invocation.proceed();
    } finally {
      if (statement != null) {
        Runnable hook = registeredHooks.remove(statement);
        if (hook != null) {
          TurnExecutionDeadlineHolder.unregisterCancelHook(hook);
        }
      }
    }
  }

  private void applyTimeout(Statement statement, int remainingSeconds) {
    try {
      int currentTimeout = statement.getQueryTimeout();
      if (currentTimeout == 0 || currentTimeout > remainingSeconds) {
        statement.setQueryTimeout(remainingSeconds);
      }
    } catch (SQLException ignored) {
      // 部分轻量 JDBC 驱动或 mock Statement 不支持 queryTimeout，不阻断主流程
    }
  }

  private void cancelQuietly(Statement statement) {
    try {
      if (!statement.isClosed()) {
        statement.cancel();
      }
    } catch (SQLException ignored) {
      // 语句已关闭或驱动不支持 cancel 时忽略
    }
  }
}
