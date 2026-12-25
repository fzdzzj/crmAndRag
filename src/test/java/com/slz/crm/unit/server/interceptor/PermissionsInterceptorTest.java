package com.slz.crm.unit.server.interceptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.slz.crm.common.annotation.RequirePermission;
import com.slz.crm.common.enumeration.PermissionOperates;
import com.slz.crm.common.exiception.BaseException;
import com.slz.crm.common.untils.BaseUnit;
import com.slz.crm.platform.contract.UserContextHolder;
import com.slz.crm.pojo.ao.RoleAO;
import com.slz.crm.pojo.entity.PermissionsEntity;
import com.slz.crm.pojo.vo.UserVO;
import com.slz.crm.server.interceptor.JWTInterceptor;
import com.slz.crm.server.interceptor.PermissionsInterceptor;
import com.slz.crm.server.properties.JwtProperties;
import com.slz.crm.server.service.PermissionService;
import com.slz.crm.server.service.UserService;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;

/**
 * 权限拦截器上下文边界测试：登录等无 token 请求未建立 BaseUnit 上下文时必须直接放行 （历史回归：登录请求在 preHandle 读取空 ThreadLocal 直接 NPE）；
 * 已建立上下文的请求仍走完整状态闸。
 */
class PermissionsInterceptorTest {

  private final PermissionsInterceptor interceptor = new PermissionsInterceptor();

  @AfterEach
  void cleanUpContext() {
    BaseUnit.removeCurrentId();
    UserContextHolder.clear();
  }

  @Test
  void preHandleShouldPassThroughWhenContextAbsent() throws Exception {
    // 模拟 JWTInterceptor 对 /user/login 提前放行且未设置上下文
    assertTrue(
        interceptor.preHandle(
            new MockHttpServletRequest("POST", "/user/login"),
            new MockHttpServletResponse(),
            handlerMethod()));
  }

  @Test
  void preHandleShouldEnforceUserStatusGateWhenContextPresent() {
    UserService userService = mock(UserService.class);
    UserVO frozen = new UserVO();
    frozen.setRoleId(0L);
    frozen.setStatus(0);
    when(userService.getById(anyLong())).thenReturn(frozen);
    setField("userService", userService);
    setField("permissionService", mock(PermissionService.class));

    RoleAO roleAO = new RoleAO();
    roleAO.setId(9L);
    BaseUnit.setCurrentRole(roleAO);

    assertThrows(
        BaseException.class,
        () ->
            interceptor.preHandle(
                new MockHttpServletRequest("GET", "/knowledge/bases"),
                new MockHttpServletResponse(),
                handlerMethod()));

    Mockito.verify(userService).getById(9L);
  }

  @Test
  void missingDeptNormalUserStillRunsOriginalRolePermissionAllowAndDeny() throws Exception {
    UserService userService = mock(UserService.class);
    PermissionService permissionService = mock(PermissionService.class);
    UserVO activeLegacy = new UserVO();
    activeLegacy.setId(75L);
    activeLegacy.setRoleId(3L);
    activeLegacy.setDeptId(null);
    activeLegacy.setStatus(1);
    when(userService.getById(75L)).thenReturn(activeLegacy);
    PermissionsEntity allow = new PermissionsEntity();
    allow.setId(PermissionOperates.SYSTEM_ASSIGN_PERMISSION.getId());
    when(permissionService.getPermissionList(3L)).thenReturn(List.of(allow));
    setField("userService", userService);
    setField("permissionService", permissionService);

    RoleAO role = new RoleAO();
    role.setId(75L);
    role.setRoleId(3L);
    BaseUnit.setCurrentRole(role);
    assertTrue(
        interceptor.preHandle(
            new MockHttpServletRequest("GET", "/permission/list"),
            new MockHttpServletResponse(),
            securedHandler()));
    assertNull(BaseUnit.getCurrentRole().getDeptId());

    when(permissionService.getPermissionList(3L)).thenReturn(List.of());
    RoleAO deniedRole = new RoleAO();
    deniedRole.setId(75L);
    deniedRole.setRoleId(3L);
    BaseUnit.setCurrentRole(deniedRole);
    BaseException denied =
        assertThrows(
            BaseException.class,
            () ->
                interceptor.preHandle(
                    new MockHttpServletRequest("GET", "/permission/list"),
                    new MockHttpServletResponse(),
                    securedHandler()));
    assertEquals(12002, denied.getCode());
  }

  @Test
  void missingDeptAdminKeepsAdminBypassWithoutPermissionLookup() throws Exception {
    UserService userService = mock(UserService.class);
    PermissionService permissionService = mock(PermissionService.class);
    UserVO adminLegacy = new UserVO();
    adminLegacy.setId(1L);
    adminLegacy.setRoleId(1L);
    adminLegacy.setDeptId(null);
    adminLegacy.setStatus(1);
    when(userService.getById(1L)).thenReturn(adminLegacy);
    setField("userService", userService);
    setField("permissionService", permissionService);

    RoleAO role = new RoleAO();
    role.setId(1L);
    role.setRoleId(1L);
    BaseUnit.setCurrentRole(role);
    assertTrue(
        interceptor.preHandle(
            new MockHttpServletRequest("GET", "/permission/list"),
            new MockHttpServletResponse(),
            securedHandler()));
    verifyNoInteractions(permissionService);
  }

  /**
   * D3 放行分支的可达边界：null 上下文只可能由 JWTInterceptor 的白名单产生。 这条跨文件依赖原先只写在 PermissionsInterceptor
   * 的注释里，这里用运行期断言钉住。
   */
  @Test
  void passThroughBranchIsOnlyReachableThroughJwtWhitelist() throws Exception {
    JWTInterceptor jwtInterceptor = jwtInterceptorRequiringToken();

    MockHttpServletRequest loginRequest = new MockHttpServletRequest("POST", "/user/login");
    assertTrue(
        jwtInterceptor.preHandle(loginRequest, new MockHttpServletResponse(), handlerMethod()));
    assertNull(BaseUnit.getCurrentRole(), "JWT 白名单分支不应建立用户上下文");
    assertTrue(interceptor.preHandle(loginRequest, new MockHttpServletResponse(), handlerMethod()));

    MockHttpServletRequest protectedRequest = new MockHttpServletRequest("GET", "/knowledge/bases");
    assertThrows(
        BaseException.class,
        () ->
            jwtInterceptor.preHandle(
                protectedRequest, new MockHttpServletResponse(), handlerMethod()));
  }

  /**
   * H-8 修复后校验：JWT 白名单已收窄为精确匹配（/login、/user/login 等），伪造子串路径（如
   * /auth/loginQrCode、/customer/login-bypass） 不再被放行，直接按未携带 token 拦截。
   */
  @Test
  void jwtLoginWhitelistEnforcesExactPathMatching() throws Exception {
    JWTInterceptor jwtInterceptor = jwtInterceptorRequiringToken();

    MockHttpServletRequest qrLogin = new MockHttpServletRequest("GET", "/auth/loginQrCode");
    assertThrows(
        BaseException.class,
        () -> jwtInterceptor.preHandle(qrLogin, new MockHttpServletResponse(), handlerMethod()));

    MockHttpServletRequest bypass = new MockHttpServletRequest("POST", "/customer/login-bypass");
    assertThrows(
        BaseException.class,
        () -> jwtInterceptor.preHandle(bypass, new MockHttpServletResponse(), handlerMethod()));

    MockHttpServletRequest logout = new MockHttpServletRequest("GET", "/user/logout");
    assertThrows(
        BaseException.class,
        () -> jwtInterceptor.preHandle(logout, new MockHttpServletResponse(), handlerMethod()));
  }

  private JWTInterceptor jwtInterceptorRequiringToken() {
    JWTInterceptor jwtInterceptor = new JWTInterceptor();
    JwtProperties properties = mock(JwtProperties.class);
    when(properties.getTokenName()).thenReturn("token");
    inject(jwtInterceptor, "jwtProperties", properties);
    return jwtInterceptor;
  }

  private static void inject(Object target, String name, Object value) {
    try {
      java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
      field.setAccessible(true);
      field.set(target, value);
    } catch (ReflectiveOperationException exception) {
      throw new IllegalStateException(exception);
    }
  }

  private void setField(String name, Object value) {
    try {
      java.lang.reflect.Field field = PermissionsInterceptor.class.getDeclaredField(name);
      field.setAccessible(true);
      field.set(interceptor, value);
    } catch (ReflectiveOperationException exception) {
      throw new IllegalStateException(exception);
    }
  }

  private HandlerMethod handlerMethod() throws NoSuchMethodException {
    return new HandlerMethod(new Object(), Object.class.getDeclaredMethod("toString"));
  }

  @RequirePermission(PermissionOperates.SYSTEM_ASSIGN_PERMISSION)
  void securedEndpoint() {}

  private HandlerMethod securedHandler() throws NoSuchMethodException {
    return new HandlerMethod(this, getClass().getDeclaredMethod("securedEndpoint"));
  }
}
