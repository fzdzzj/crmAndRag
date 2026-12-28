package com.slz.crm.server.config;

import com.slz.crm.platform.resilience.TurnExecutionDeadlineHolder;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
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
      method = "parameterize",
      args = {Statement.class}),
  @Signature(
      type = StatementHandler.class,
      method = "query",
      args = {Statement.class, ResultHandler.class}),
  @Signature(
      type = StatementHandler.class,
      method = "update",
      args = {Statement.class}),
  @Signature(
      type = StatementHandler.class,
      method = "batch",
      args = {Statement.class})
})
public class TurnDeadlineStatementInterceptor implements Interceptor {

  private final Map<Statement, HookRegistration> registeredHooks =
      Collections.synchronizedMap(new IdentityHashMap<>());

  @Override
  public Object intercept(Invocation invocation) throws Throwable {
    String methodName = invocation.getMethod().getName();
    Object result;
    if ("prepare".equals(methodName)) {
      result = handlePrepare(invocation);
    } else if ("parameterize".equals(methodName)) {
      result = handleParameterize(invocation);
    } else {
      result = handleExecute(invocation);
    }
    return result;
  }

  private Object handlePrepare(Invocation invocation) throws Throwable {
    sweepClosedStatements();
    Object prepared = invocation.proceed();
    Integer remainingSeconds = TurnExecutionDeadlineHolder.remainingSecondsCeil();
    TurnExecutionDeadlineHolder.DeadlineScope scope = TurnExecutionDeadlineHolder.current();
    if (remainingSeconds != null && scope != null && prepared instanceof Statement statement) {
      applyTimeout(statement, remainingSeconds);
      Runnable cancelHook = () -> cancelQuietly(statement);
      Runnable exitCleanup = () -> cleanupRegistration(statement);
      scope.registerCancelHook(cancelHook);
      scope.registerExitCleanup(exitCleanup);
      registeredHooks.put(statement, new HookRegistration(scope, cancelHook, exitCleanup));
    }
    return prepared;
  }

  private Object handleParameterize(Invocation invocation) throws Throwable {
    Statement statement = statementFromArgs(invocation);
    try {
      return invocation.proceed();
    } catch (Throwable error) {
      cleanupRegistration(statement);
      throw error;
    }
  }

  private Object handleExecute(Invocation invocation) throws Throwable {
    Statement statement = statementFromArgs(invocation);
    try {
      return invocation.proceed();
    } finally {
      cleanupRegistration(statement);
    }
  }

  private Statement statementFromArgs(Invocation invocation) {
    Object[] args = invocation.getArgs();
    return args != null && args.length > 0 && args[0] instanceof Statement s ? s : null;
  }

  private void cleanupRegistration(Statement statement) {
    if (statement == null) {
      return;
    }
    HookRegistration registration = registeredHooks.remove(statement);
    if (registration != null && registration.scope != null) {
      registration.scope.unregisterCancelHook(registration.cancelHook);
      registration.scope.unregisterExitCleanup(registration.exitCleanup);
    }
  }

  private void sweepClosedStatements() {
    if (registeredHooks.isEmpty()) {
      return;
    }
    List<Statement> stale = new ArrayList<>();
    synchronized (registeredHooks) {
      for (Map.Entry<Statement, HookRegistration> entry : registeredHooks.entrySet()) {
        Statement statement = entry.getKey();
        if (isClosedQuietly(statement) || entry.getValue().scope.isCancelled()) {
          stale.add(statement);
        }
      }
    }
    for (Statement statement : stale) {
      cleanupRegistration(statement);
    }
  }

  private boolean isClosedQuietly(Statement statement) {
    boolean closed = false;
    try {
      closed = statement.isClosed();
    } catch (SQLException ignored) {
      closed = true;
    }
    return closed;
  }

  private record HookRegistration(
      TurnExecutionDeadlineHolder.DeadlineScope scope, Runnable cancelHook, Runnable exitCleanup) {}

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
