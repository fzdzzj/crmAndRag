package com.slz.crm.unit.server.interceptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.slz.crm.common.enumeration.DataScopeLevel;
import com.slz.crm.common.enumeration.ErrorCode;
import com.slz.crm.common.exiception.BaseException;
import com.slz.crm.common.untils.BaseUnit;
import com.slz.crm.common.untils.JwtUntil;
import com.slz.crm.platform.contract.UserContext;
import com.slz.crm.platform.contract.UserContextHolder;
import com.slz.crm.pojo.ao.RoleAO;
import com.slz.crm.pojo.entity.UserEntity;
import com.slz.crm.server.interceptor.JWTInterceptor;
import com.slz.crm.server.mapper.UserMapper;
import com.slz.crm.server.properties.JwtProperties;
import com.slz.crm.server.service.support.TokenBlacklistService;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;

/** JWT 拦截器路径匹配、黑名单与用户状态阻断单元测试（harden-login-security H-8, H-9）。 */
@DisplayName("JWTInterceptor 路径精准放行、登出黑名单与状态即时感知测试")
class JWTInterceptorTest {

  private static final String TEST_SECRET = "unit-test-secret-key-0123456789abcdef-0123456789";

  private JWTInterceptor jwtInterceptor;
  private UserMapper userMapper;
  private TokenBlacklistService tokenBlacklistService;

  @BeforeEach
  void setUp() {
    BaseUnit.removeCurrentId();
    UserContextHolder.clear();
    jwtInterceptor = new JWTInterceptor();
    JwtProperties properties = mock(JwtProperties.class);
    when(properties.getTokenName()).thenReturn("token");
    when(properties.getSecretKey()).thenReturn(TEST_SECRET);

    userMapper = mock(UserMapper.class);
    tokenBlacklistService = new TokenBlacklistService();

    injectField(jwtInterceptor, "jwtProperties", properties);
    injectField(jwtInterceptor, "userMapper", userMapper);
    injectField(jwtInterceptor, "tokenBlacklistService", tokenBlacklistService);
  }

  @AfterEach
  void tearDown() {
    BaseUnit.removeCurrentId();
    UserContextHolder.clear();
  }

  @Test
  @DisplayName("OPTIONS 预检请求应直接放行并置响应状态为 200，终止后续拦截链")
  void optionsRequestShouldReturnOkAndStopInterceptorChain() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("OPTIONS", "/customer/company");
    MockHttpServletResponse response = new MockHttpServletResponse();

    boolean result = jwtInterceptor.preHandle(request, response, dummyHandler());

    assertFalse(result, "OPTIONS 请求应返回 false 阻断后续拦截");
    assertEquals(HttpServletResponse.SC_OK, response.getStatus());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/login",
        "/user/login",
        "/health",
        "/public/attachment/download",
        "/public/files/test.png"
      })
  @DisplayName("合法白名单路径无需 Token 直接放行")
  void validWhitelistPathsShouldPassWithoutToken(String path) throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
    MockHttpServletResponse response = new MockHttpServletResponse();

    boolean result = jwtInterceptor.preHandle(request, response, dummyHandler());

    assertTrue(result, "合法白名单路径应放行: " + path);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/customer/login-bypass",
        "/auth/loginQrCode",
        "/user/login/bypass",
        "/api/v1/login/extra",
        "/login-test",
        "/fake/login"
      })
  @DisplayName("包含 login 子串的伪造路径未携带 Token 时应被严格拦截，抛出 TOKEN_ERROR")
  void pseudoLoginPathsMustBeBlockedWhenTokenAbsent(String path) {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
    MockHttpServletResponse response = new MockHttpServletResponse();

    BaseException ex =
        assertThrows(
            BaseException.class,
            () -> jwtInterceptor.preHandle(request, response, dummyHandler()),
            "伪造路径应被拦截: " + path);

    assertEquals(ErrorCode.TOKEN_ERROR.getCode(), ex.getCode());
    assertEquals(ErrorCode.TOKEN_ERROR.getMessage(), ex.getMessage());
  }

  @Test
  @DisplayName("有效 Token 且用户状态正常(status=1)时成功放行并建立上下文")
  void validTokenWithActiveUserShouldPassAndSetContext() throws Exception {
    String token = generateToken(101L);
    UserEntity user = new UserEntity();
    user.setId(101L);
    user.setRoleId(3L);
    user.setDeptId(7L);
    user.setRealName("测试用户");
    user.setStatus(1);
    when(userMapper.selectById(101L)).thenReturn(user);

    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/customer/company");
    request.addHeader("token", token);
    MockHttpServletResponse response = new MockHttpServletResponse();

    boolean result = jwtInterceptor.preHandle(request, response, dummyHandler());

    assertTrue(result);
    assertNotNull(BaseUnit.getCurrentRole());
    assertEquals(101L, BaseUnit.getCurrentRole().getId());
    assertEquals(3L, BaseUnit.getCurrentRole().getRoleId());
    assertEquals(7L, BaseUnit.getCurrentRole().getDeptId());
    assertEquals(
        new UserContext(101L, 3L, 7L, DataScopeLevel.NONE, "测试用户"), UserContextHolder.current());
  }

  @Test
  @DisplayName("有效旧账号缺部门或部门无效时仍保留 CRM 角色，但不伪造 UserContext")
  void validTokenWithMissingOrInvalidDeptKeepsRoleButSkipsUserContext() throws Exception {
    Long[] deptIds = {null, 0L, -7L};
    for (Long deptId : deptIds) {
      BaseUnit.removeCurrentId();
      UserContextHolder.clear();
      String token = generateToken(106L);
      UserEntity user = new UserEntity();
      user.setId(106L);
      user.setRoleId(3L);
      user.setDeptId(deptId);
      user.setRealName("旧账号");
      user.setStatus(1);
      when(userMapper.selectById(106L)).thenReturn(user);

      MockHttpServletRequest request = new MockHttpServletRequest("GET", "/customer/company");
      request.addHeader("token", token);

      assertTrue(jwtInterceptor.preHandle(request, new MockHttpServletResponse(), dummyHandler()));
      assertNotNull(BaseUnit.getCurrentRole());
      assertEquals(106L, BaseUnit.getCurrentRole().getId());
      assertEquals(3L, BaseUnit.getCurrentRole().getRoleId());
      assertEquals(deptId, BaseUnit.getCurrentRole().getDeptId());
      assertNull(UserContextHolder.current());
    }
  }

  @Test
  @DisplayName("管理员旧账号缺部门仍保留 roleId=1，原超管判定不受影响")
  void adminWithoutDeptKeepsAdminRoleWithoutInvalidUserContext() throws Exception {
    String token = generateToken(107L);
    UserEntity user = new UserEntity();
    user.setId(107L);
    user.setRoleId(1L);
    user.setDeptId(null);
    user.setRealName("旧管理员");
    user.setStatus(1);
    when(userMapper.selectById(107L)).thenReturn(user);

    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/permission/list");
    request.addHeader("token", token);

    assertTrue(jwtInterceptor.preHandle(request, new MockHttpServletResponse(), dummyHandler()));
    assertEquals(1L, BaseUnit.getCurrentRole().getRoleId());
    assertNull(UserContextHolder.current());
  }

  @Test
  @DisplayName("真实无效 Token 与不存在用户认证失败时清理已残留的两套身份")
  void invalidTokenAndMissingUserClearStaleIdentity() {
    seedStaleIdentity();
    String wrongSecretToken =
        JwtUntil.createJWT(
            "wrong-secret-key-0123456789abcdef-0123456789", 3_600_000L, Map.of("userID", 101L));
    MockHttpServletRequest invalidRequest = new MockHttpServletRequest("GET", "/customer/company");
    invalidRequest.addHeader("token", wrongSecretToken);

    BaseException invalid =
        assertThrows(
            BaseException.class,
            () ->
                jwtInterceptor.preHandle(
                    invalidRequest, new MockHttpServletResponse(), dummyHandler()));
    assertEquals(ErrorCode.TOKEN_INVALID.getCode(), invalid.getCode());
    assertNull(BaseUnit.getCurrentRole());
    assertNull(UserContextHolder.current());

    seedStaleIdentity();
    when(userMapper.selectById(999L)).thenReturn(null);
    MockHttpServletRequest missingUserRequest =
        new MockHttpServletRequest("GET", "/customer/company");
    missingUserRequest.addHeader("token", generateToken(999L));

    BaseException missingUser =
        assertThrows(
            BaseException.class,
            () ->
                jwtInterceptor.preHandle(
                    missingUserRequest, new MockHttpServletResponse(), dummyHandler()));
    assertEquals(ErrorCode.TOKEN_INVALID.getCode(), missingUser.getCode());
    assertNull(BaseUnit.getCurrentRole());
    assertNull(UserContextHolder.current());
  }

  @Test
  @DisplayName("同一请求线程切换正常部门与缺部门账号时不会遗留上一位用户的 UserContext")
  void sameThreadSwitchBetweenNormalAndMissingDeptAccountsClearsIdentity() throws Exception {
    String normalToken = generateToken(108L);
    UserEntity normal = new UserEntity();
    normal.setId(108L);
    normal.setRoleId(3L);
    normal.setDeptId(7L);
    normal.setRealName("正常账号");
    normal.setStatus(1);
    when(userMapper.selectById(108L)).thenReturn(normal);
    String legacyToken = generateToken(109L);
    UserEntity legacy = new UserEntity();
    legacy.setId(109L);
    legacy.setRoleId(4L);
    legacy.setDeptId(null);
    legacy.setRealName("旧账号");
    legacy.setStatus(1);
    when(userMapper.selectById(109L)).thenReturn(legacy);

    MockHttpServletRequest first = new MockHttpServletRequest("GET", "/customer/company");
    first.addHeader("token", normalToken);
    assertTrue(jwtInterceptor.preHandle(first, new MockHttpServletResponse(), dummyHandler()));
    assertNotNull(UserContextHolder.current());
    assertEquals("正常账号", UserContextHolder.current().displayName());
    jwtInterceptor.afterCompletion(first, new MockHttpServletResponse(), dummyHandler(), null);

    MockHttpServletRequest second = new MockHttpServletRequest("GET", "/customer/company");
    second.addHeader("token", legacyToken);
    assertTrue(jwtInterceptor.preHandle(second, new MockHttpServletResponse(), dummyHandler()));
    assertEquals(4L, BaseUnit.getCurrentRole().getRoleId());
    assertNull(UserContextHolder.current());
    jwtInterceptor.afterCompletion(second, new MockHttpServletResponse(), dummyHandler(), null);
    assertNull(BaseUnit.getCurrentRole());
    assertNull(UserContextHolder.current());
  }

  @Test
  @DisplayName("请求结束后同时清理论坛线程与契约身份，避免复用线程串号")
  void completionShouldClearBothIdentityContexts() throws Exception {
    BaseUnit.setCurrentRole(new com.slz.crm.pojo.ao.RoleAO());
    UserContextHolder.set(new UserContext(101L, 3L, 7L, DataScopeLevel.NONE, "测试用户"));

    jwtInterceptor.afterCompletion(
        new MockHttpServletRequest("GET", "/customer/company"),
        new MockHttpServletResponse(),
        dummyHandler(),
        null);

    assertTrue(BaseUnit.getCurrentRole() == null);
    assertTrue(UserContextHolder.current() == null);
  }

  @Test
  @DisplayName("已加入登出黑名单的 Token 必须直接抛出 TOKEN_INVALID")
  void blacklistedTokenShouldThrowTokenInvalid() {
    String token = generateToken(102L);
    tokenBlacklistService.addToBlacklist(token);

    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/customer/company");
    request.addHeader("token", token);
    MockHttpServletResponse response = new MockHttpServletResponse();

    BaseException ex =
        assertThrows(
            BaseException.class, () -> jwtInterceptor.preHandle(request, response, dummyHandler()));

    assertEquals(ErrorCode.TOKEN_INVALID.getCode(), ex.getCode());
  }

  @Test
  @DisplayName("冻结用户(status=0)请求应被前置阻断抛出 USER_IS_FROZEN (12006)")
  void frozenUserShouldBeBlockedWithUserIsFrozen() {
    String token = generateToken(103L);
    UserEntity user = new UserEntity();
    user.setId(103L);
    user.setRoleId(0L);
    user.setStatus(0);
    when(userMapper.selectById(103L)).thenReturn(user);

    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/customer/company");
    request.addHeader("token", token);
    MockHttpServletResponse response = new MockHttpServletResponse();

    BaseException ex =
        assertThrows(
            BaseException.class, () -> jwtInterceptor.preHandle(request, response, dummyHandler()));

    assertEquals(ErrorCode.USER_IS_FROZEN.getCode(), ex.getCode());
  }

  @Test
  @DisplayName("离职用户(status=2)请求应被前置阻断抛出 USER_IS_QUIT (12007)")
  void quitUserShouldBeBlockedWithUserIsQuit() {
    String token = generateToken(104L);
    UserEntity user = new UserEntity();
    user.setId(104L);
    user.setRoleId(2L);
    user.setStatus(2);
    when(userMapper.selectById(104L)).thenReturn(user);

    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/customer/company");
    request.addHeader("token", token);
    MockHttpServletResponse response = new MockHttpServletResponse();

    BaseException ex =
        assertThrows(
            BaseException.class, () -> jwtInterceptor.preHandle(request, response, dummyHandler()));

    assertEquals(ErrorCode.USER_IS_QUIT.getCode(), ex.getCode());
  }

  @Test
  @DisplayName("其他异常状态(status=3)请求应被前置阻断抛出 USER_STATUS_EXCEPTION (12003)")
  void abnormalStatusUserShouldBeBlockedWithUserStatusException() {
    String token = generateToken(105L);
    UserEntity user = new UserEntity();
    user.setId(105L);
    user.setRoleId(4L);
    user.setStatus(3);
    when(userMapper.selectById(105L)).thenReturn(user);

    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/customer/company");
    request.addHeader("token", token);
    MockHttpServletResponse response = new MockHttpServletResponse();

    BaseException ex =
        assertThrows(
            BaseException.class, () -> jwtInterceptor.preHandle(request, response, dummyHandler()));

    assertEquals(ErrorCode.USER_STATUS_EXCEPTION.getCode(), ex.getCode());
  }

  private String generateToken(Long userId) {
    return JwtUntil.createJWT(TEST_SECRET, 3_600_000L, Map.of("userID", userId));
  }

  private void seedStaleIdentity() {
    RoleAO stale = new RoleAO();
    stale.setId(100L);
    stale.setRoleId(3L);
    BaseUnit.setCurrentRole(stale);
    UserContextHolder.set(new UserContext(100L, 3L, 7L, DataScopeLevel.NONE, "残留身份"));
  }

  private HandlerMethod dummyHandler() throws NoSuchMethodException {
    return new HandlerMethod(this, getClass().getDeclaredMethod("dummyHandler"));
  }

  private static void injectField(Object target, String fieldName, Object value) {
    try {
      java.lang.reflect.Field field = target.getClass().getDeclaredField(fieldName);
      field.setAccessible(true);
      field.set(target, value);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
  }
}
