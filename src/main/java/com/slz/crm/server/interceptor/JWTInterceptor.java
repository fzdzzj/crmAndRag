package com.slz.crm.server.interceptor;

import com.slz.crm.common.enumeration.DataScopeLevel;
import com.slz.crm.common.enumeration.ErrorCode;
import com.slz.crm.common.exiception.BaseException;
import com.slz.crm.common.untils.BaseUnit;
import com.slz.crm.common.untils.JwtUntil;
import com.slz.crm.platform.contract.UserContext;
import com.slz.crm.platform.contract.UserContextHolder;
import com.slz.crm.pojo.ao.RoleAO;
import com.slz.crm.pojo.entity.UserEntity;
import com.slz.crm.server.mapper.UserMapper;
import com.slz.crm.server.properties.JwtProperties;
import com.slz.crm.server.service.support.TokenBlacklistService;
import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.AsyncHandlerInterceptor;

@Configuration
@Slf4j
public class JWTInterceptor implements AsyncHandlerInterceptor {
  @Autowired private JwtProperties jwtProperties;

  @Autowired private UserMapper userMapper;

  @Autowired private TokenBlacklistService tokenBlacklistService;

  @Override
  public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
      throws Exception {
    // 线程复用前先清掉上一位用户可能遗留的两套身份；认证失败也不得留下半套上下文。
    clearIdentityContexts();
    final boolean shouldContinue;
    if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
      response.setStatus(HttpServletResponse.SC_OK);
      shouldContinue = false;
    } else if (isPublicPath(request.getRequestURI())) {
      shouldContinue = true;
    } else {
      authenticate(request);
      shouldContinue = true;
    }
    return shouldContinue;
  }

  private boolean isPublicPath(String uri) {
    return "/login".equals(uri)
        || "/user/login".equals(uri)
        || "/health".equals(uri)
        || (uri != null && uri.startsWith("/public/"));
  }

  /**
   * 请求线程复用前同时清掉两套身份：JWT 认证写入了契约口径，旧 {@code BaseUnit} 仍被业务代码消费。
   *
   * <p>必须在请求结束后清理，不能依赖异步任务里 {@code doStreamChat} 的 finally 清端口线程。
   */
  @Override
  public void afterCompletion(
      HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
    clearIdentityContexts();
  }

  /**
   * 首次异步分发返回时 Spring MVC 只回调本方法而不回调 {@code afterCompletion}；必须在请求线程交还容器前清理两套身份，
   * 避免线程复用串号。异步任务的身份快照已在此前提交时由 {@code MdcTaskDecorator} 捕获。
   */
  @Override
  public void afterConcurrentHandlingStarted(
      HttpServletRequest request, HttpServletResponse response, Object handler) {
    clearIdentityContexts();
  }

  private void clearIdentityContexts() {
    BaseUnit.removeCurrentId();
    UserContextHolder.clear();
  }

  @SuppressWarnings("PMD.AvoidCatchingGenericException") // 鉴权边界：JWT解析+ORM查用户多源，失败统一按TOKEN无效拦截
  private void authenticate(HttpServletRequest request) {
    String token = request.getHeader(jwtProperties.getTokenName());
    if (Objects.isNull(token)) {
      throw new BaseException(ErrorCode.TOKEN_ERROR);
    }
    if (tokenBlacklistService != null && tokenBlacklistService.isBlacklisted(token)) {
      throw new BaseException(ErrorCode.TOKEN_INVALID);
    }

    try {
      Claims claims = JwtUntil.parseJWT(jwtProperties.getSecretKey(), token);
      Long userID = claims.get("userID", Long.class);

      UserEntity user = userMapper.selectById(userID);
      if (user == null) {
        throw new BaseException(ErrorCode.TOKEN_INVALID, "用户不存在，请重新登录");
      }

      checkUserStatus(user);

      installAuthenticatedIdentity(userID, user);
    } catch (BaseException e) {
      clearIdentityContexts();
      throw e;
    } catch (Exception e) {
      clearIdentityContexts();
      throw new BaseException(ErrorCode.TOKEN_INVALID);
    }
  }

  /**
   * 认证通过后保留 CRM 原有 RoleAO 身份；只有可信用户记录满足冻结 {@link UserContext} 契约时才建立部门范围上下文。
   *
   * <p>缺部门或部门值无效的旧账号仍按 JWT + 状态闸放行进入原 CRM 角色/端点权限链；不伪造部门，也不放宽契约校验。
   */
  private void installAuthenticatedIdentity(Long userId, UserEntity user) {
    RoleAO roleAO = new RoleAO();
    roleAO.setRoleId(user.getRoleId());
    roleAO.setId(userId);
    roleAO.setDeptId(user.getDeptId());
    BaseUnit.setCurrentRole(roleAO);

    UserContext userContext = buildUserContext(userId, user);
    if (userContext == null) {
      UserContextHolder.clear();
      log.debug("账号 userId={} 缺少有效部门，保留 CRM 角色上下文但不建立 UserContext", userId);
    } else {
      UserContextHolder.set(userContext);
    }
  }

  /** 部门来自同一次查库的用户记录；不满足契约时返回 null，绝不构造无效 UserContext。 */
  private UserContext buildUserContext(Long userId, UserEntity user) {
    UserContext result = null;
    Long deptId = user.getDeptId();
    if (deptId != null && deptId > 0) {
      try {
        result =
            new UserContext(
                userId, user.getRoleId(), deptId, DataScopeLevel.NONE, user.getRealName());
      } catch (IllegalArgumentException exception) {
        log.debug("账号 userId={} 不满足 UserContext 身份契约，跳过契约上下文: {}", userId, exception.getMessage());
      }
    }
    return result;
  }

  private void checkUserStatus(UserEntity user) {
    Integer status = user.getStatus();
    Long roleId = user.getRoleId();
    if (status == null || status != 1) {
      if (Long.valueOf(2L).equals(roleId) || Integer.valueOf(2).equals(status)) {
        throw new BaseException(ErrorCode.USER_IS_QUIT);
      }
      if (Long.valueOf(0L).equals(roleId) || Integer.valueOf(0).equals(status)) {
        throw new BaseException(ErrorCode.USER_IS_FROZEN);
      }
      throw new BaseException(ErrorCode.USER_STATUS_EXCEPTION);
    }
  }
}
