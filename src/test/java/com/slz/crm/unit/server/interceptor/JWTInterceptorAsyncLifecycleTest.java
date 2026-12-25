package com.slz.crm.unit.server.interceptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.slz.crm.common.enumeration.DataScopeLevel;
import com.slz.crm.common.enumeration.ErrorCode;
import com.slz.crm.common.untils.BaseUnit;
import com.slz.crm.common.untils.JwtUntil;
import com.slz.crm.platform.contract.AssistantChatRequest;
import com.slz.crm.platform.contract.UserContext;
import com.slz.crm.platform.contract.UserContextHolder;
import com.slz.crm.platform.trace.RequestTraceFilter;
import com.slz.crm.pojo.ao.RoleAO;
import com.slz.crm.pojo.entity.AiSessionEntity;
import com.slz.crm.pojo.entity.UserEntity;
import com.slz.crm.server.ai.AiChatImageService;
import com.slz.crm.server.ai.AiChatResume;
import com.slz.crm.server.controller.AiChatController;
import com.slz.crm.server.handler.GlobalExceptionHandler;
import com.slz.crm.server.interceptor.JWTInterceptor;
import com.slz.crm.server.mapper.UserMapper;
import com.slz.crm.server.properties.AiProperties;
import com.slz.crm.server.properties.JwtProperties;
import com.slz.crm.server.service.AiChatService;
import com.slz.crm.server.service.AiMessageService;
import com.slz.crm.server.service.AiSessionService;
import com.slz.crm.server.service.support.TokenBlacklistService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 真实 JWTInterceptor + AiChatController + RequestTraceFilter 的 MVC 生命周期回归。
 *
 * <p>SSE 初次分发返回时 SseEmitter 仍活跃，请求线程必须已经释放两套身份 ThreadLocal；终态 asyncDispatch
 * 返回后同样必须为空。同步请求、异常收尾、同线程复用以及无令牌请求共用同一套管线断言。
 */
@DisplayName("JWTInterceptor 请求线程身份生命周期：同步、SSE 初次分发、终态续传与异常收尾")
class JWTInterceptorAsyncLifecycleTest {

  private static final String TEST_SECRET =
      "async-lifecycle-secret-key-0123456789abcdef-0123456789";
  private static final long ALICE_ID = 9001L;
  private static final long BOB_ID = 9002L;
  private static final long CHARLIE_ID = 9003L;

  private JWTInterceptor jwtInterceptor;
  private UserMapper userMapper;
  private AiChatService aiChatService;
  private AiSessionService aiSessionService;
  private MockMvc mockMvc;

  @BeforeEach
  void setUp() {
    BaseUnit.removeCurrentId();
    UserContextHolder.clear();

    JwtProperties jwtProperties = new JwtProperties();
    jwtProperties.setTokenName("token");
    jwtProperties.setSecretKey(TEST_SECRET);

    userMapper = mock(UserMapper.class);
    when(userMapper.selectById(ALICE_ID)).thenReturn(user(ALICE_ID, 3L, 7L, "合成甲"));
    when(userMapper.selectById(BOB_ID)).thenReturn(user(BOB_ID, 4L, 8L, "合成乙"));
    when(userMapper.selectById(CHARLIE_ID)).thenReturn(user(CHARLIE_ID, 5L, null, "缺部门旧账号"));

    jwtInterceptor = new JWTInterceptor();
    ReflectionTestUtils.setField(jwtInterceptor, "jwtProperties", jwtProperties);
    ReflectionTestUtils.setField(jwtInterceptor, "userMapper", userMapper);
    ReflectionTestUtils.setField(
        jwtInterceptor, "tokenBlacklistService", new TokenBlacklistService());

    aiChatService = mock(AiChatService.class);
    aiSessionService = mock(AiSessionService.class);
    AiChatController controller = new AiChatController();
    ReflectionTestUtils.setField(controller, "aiChatService", aiChatService);
    ReflectionTestUtils.setField(controller, "aiSessionService", aiSessionService);
    ReflectionTestUtils.setField(controller, "aiMessageService", mock(AiMessageService.class));
    ReflectionTestUtils.setField(controller, "aiProperties", new AiProperties());
    ReflectionTestUtils.setField(controller, "aiChatImageService", mock(AiChatImageService.class));

    mockMvc =
        MockMvcBuilders.standaloneSetup(controller)
            .addInterceptors(jwtInterceptor)
            .addFilters(new RequestTraceFilter())
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
  }

  @AfterEach
  void tearDown() {
    BaseUnit.removeCurrentId();
    UserContextHolder.clear();
  }

  @Test
  void synchronousRequestSeesIdentityInControllerThenClearsAfterCompletion() throws Exception {
    AtomicReference<String> observed = new AtomicReference<>();
    when(aiSessionService.createSession(eq(ALICE_ID), eq("同步会话")))
        .thenAnswer(
            invocation -> {
              observed.set(describeIdentity());
              return new AiSessionEntity();
            });

    mockMvc
        .perform(post("/ai/sessions").header("token", token(ALICE_ID)).param("title", "同步会话"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(1));

    assertThat(observed.get())
        .isEqualTo(
            "thread="
                + Thread.currentThread().getName()
                + " baseUnit=(id=9001,role=3,dept=7) user=(user=9001,dept=7,name=合成甲)");
    assertRequestThreadCleared("synchronous request completion");
  }

  @Test
  void sseInitialDispatchClearsRequestThreadWhileEmitterRemainsActive() throws Exception {
    assertSseInitialAndTerminalCleanup();
  }

  @Test
  void lastEventIdResumeConnectionAlsoClearsBeforeAndAfterTerminalDispatch() throws Exception {
    List<SseEmitter> emitters = new ArrayList<>();
    List<AiChatResume> resumes = new ArrayList<>();
    doAnswer(
            invocation -> {
              SseEmitter emitter = invocation.getArgument(1);
              AiChatResume resume = invocation.getArgument(2);
              emitters.add(emitter);
              resumes.add(resume);
              return null;
            })
        .when(aiChatService)
        .streamChat(
            any(AssistantChatRequest.class), any(SseEmitter.class), nullable(AiChatResume.class));

    MvcResult initial =
        mockMvc
            .perform(
                post("/ai/chat/stream")
                    .header("token", token(ALICE_ID))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"message\":\"首次连接保持活跃\",\"useKnowledgeBase\":true}"))
            .andExpect(request().asyncStarted())
            .andReturn();
    assertThat(initial.getRequest().isAsyncStarted()).isTrue();
    System.out.println(
        "initial SSE dispatch returned: asyncStarted="
            + initial.getRequest().isAsyncStarted()
            + " "
            + contextPresence());
    assertRequestThreadCleared("initial SSE dispatch returned while emitter active");

    MvcResult resumed =
        mockMvc
            .perform(
                post("/ai/chat/stream")
                    .header("token", token(ALICE_ID))
                    .header("Last-Event-ID", "gen-resume:1")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"message\":\"终态续传同一生成\"}"))
            .andExpect(request().asyncStarted())
            .andReturn();
    assertThat(resumed.getRequest().isAsyncStarted()).isTrue();
    assertRequestThreadCleared(
        "Last-Event-ID resume initial dispatch returned while emitter active");
    assertThat(resumes).containsExactly(null, new AiChatResume("gen-resume", "gen-resume:1"));

    for (SseEmitter emitter : emitters) {
      emitter.complete();
    }
    mockMvc.perform(asyncDispatch(initial)).andExpect(status().isOk());
    assertRequestThreadCleared("first SSE connection terminal asyncDispatch returned");
    mockMvc.perform(asyncDispatch(resumed)).andExpect(status().isOk());
    assertRequestThreadCleared("resumed SSE connection terminal asyncDispatch returned");
  }

  @Test
  void sameRequestThreadReusesAcrossAccountsAndMissingTokenLeavesNoIdentity() throws Exception {
    List<String> observed = new ArrayList<>();
    when(aiSessionService.createSession(eq(ALICE_ID), eq("甲")))
        .thenAnswer(
            invocation -> {
              observed.add(describeIdentity());
              return new AiSessionEntity();
            });
    when(aiSessionService.createSession(eq(BOB_ID), eq("乙")))
        .thenAnswer(
            invocation -> {
              observed.add(describeIdentity());
              return new AiSessionEntity();
            });
    when(aiSessionService.createSession(eq(CHARLIE_ID), eq("缺部门")))
        .thenAnswer(
            invocation -> {
              observed.add(describeIdentity());
              return new AiSessionEntity();
            });

    mockMvc
        .perform(post("/ai/sessions").header("token", token(ALICE_ID)).param("title", "甲"))
        .andExpect(status().isOk());
    assertRequestThreadCleared("account A request completion");
    String threadAfterAlice = Thread.currentThread().getName();

    mockMvc
        .perform(post("/ai/sessions").header("token", token(CHARLIE_ID)).param("title", "缺部门"))
        .andExpect(status().isOk());
    assertRequestThreadCleared("legacy missing-dept account completion on the same thread");

    mockMvc
        .perform(post("/ai/sessions").header("token", token(BOB_ID)).param("title", "乙"))
        .andExpect(status().isOk());
    assertRequestThreadCleared("account B request completion on the same thread");
    assertThat(observed).hasSize(3);
    assertThat(observed.get(0))
        .isEqualTo(
            "thread="
                + threadAfterAlice
                + " baseUnit=(id=9001,role=3,dept=7) user=(user=9001,dept=7,name=合成甲)");
    assertThat(observed.get(1))
        .isEqualTo("thread=" + threadAfterAlice + " baseUnit=(id=9003,role=5,dept=null) user=null")
        .doesNotContain("9001", "合成甲", "9002", "合成乙");
    assertThat(observed.get(2))
        .isEqualTo(
            "thread="
                + threadAfterAlice
                + " baseUnit=(id=9002,role=4,dept=8) user=(user=9002,dept=8,name=合成乙)");
    assertThat(observed.get(2)).doesNotContain("9003", "缺部门旧账号");

    mockMvc
        .perform(post("/ai/sessions").param("title", "无令牌"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(ErrorCode.TOKEN_ERROR.getCode()));

    verify(aiSessionService, times(3)).createSession(any(), any());
    verify(aiSessionService, never()).createSession(any(), eq("无令牌"));
    assertRequestThreadCleared("anonymous request completion on the same thread");
  }

  @Test
  void missingDeptAccountSeesRoleOnlyAndClearsAfterSseInitialAndTerminalDispatch()
      throws Exception {
    AtomicReference<SseEmitter> emitterRef = new AtomicReference<>();
    AtomicReference<String> observedOnSubmit = new AtomicReference<>();
    doAnswer(
            invocation -> {
              SseEmitter emitter = invocation.getArgument(1);
              emitterRef.set(emitter);
              observedOnSubmit.set(describeIdentity());
              return null;
            })
        .when(aiChatService)
        .streamChat(
            any(AssistantChatRequest.class), any(SseEmitter.class), nullable(AiChatResume.class));

    MvcResult initial =
        mockMvc
            .perform(
                post("/ai/chat/stream")
                    .header("token", token(CHARLIE_ID))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"message\":\"缺部门旧账号保持认证与权限链路\",\"useKnowledgeBase\":true}"))
            .andExpect(request().asyncStarted())
            .andReturn();

    assertThat(observedOnSubmit.get())
        .contains("baseUnit=(id=9003,role=5,dept=null)")
        .endsWith("user=null");
    assertThat(initial.getRequest().isAsyncStarted()).isTrue();
    assertRequestThreadCleared("missing-dept initial SSE dispatch returned while emitter active");

    emitterRef.get().complete();
    mockMvc.perform(asyncDispatch(initial)).andExpect(status().isOk());
    assertRequestThreadCleared("missing-dept terminal async dispatch returned");
  }

  @Test
  void malformedTokenRejectsWithTokenInvalidAndClearsStaleIdentity() throws Exception {
    BaseUnit.setCurrentRole(new RoleAO());
    UserContextHolder.set(new UserContext(9001L, 3L, 7L, DataScopeLevel.NONE, "合成甲"));

    mockMvc
        .perform(post("/ai/sessions").header("token", "not-a-real-jwt").param("title", "无效令牌"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(ErrorCode.TOKEN_INVALID.getCode()));

    assertRequestThreadCleared("invalid token rejection");
    verify(aiSessionService, never()).createSession(any(), any());
  }

  @Test
  void exceptionDuringRequestStillClearsIdentityOnRequestThread() throws Exception {
    when(aiSessionService.createSession(eq(ALICE_ID), eq("异常")))
        .thenThrow(new IllegalStateException("synthetic controller failure"));

    mockMvc
        .perform(post("/ai/sessions").header("token", token(ALICE_ID)).param("title", "异常"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(ErrorCode.INTERNAL_SERVER_ERROR.getCode()));

    assertRequestThreadCleared("exception completion");
  }

  private void assertSseInitialAndTerminalCleanup() throws Exception {
    AtomicReference<SseEmitter> emitterRef = new AtomicReference<>();
    AtomicReference<String> observedOnSubmit = new AtomicReference<>();
    doAnswer(
            invocation -> {
              SseEmitter emitter = invocation.getArgument(1);
              emitterRef.set(emitter);
              observedOnSubmit.set(describeIdentity());
              return null;
            })
        .when(aiChatService)
        .streamChat(
            any(AssistantChatRequest.class), any(SseEmitter.class), nullable(AiChatResume.class));

    MvcResult initial =
        mockMvc
            .perform(
                post("/ai/chat/stream")
                    .header("token", token(ALICE_ID))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"message\":\"保持活跃再终态\",\"useKnowledgeBase\":true}"))
            .andExpect(request().asyncStarted())
            .andReturn();

    System.out.println(
        "initial SSE dispatch returned: asyncStarted="
            + initial.getRequest().isAsyncStarted()
            + " "
            + contextPresence());
    assertThat(observedOnSubmit.get())
        .contains("baseUnit=(id=9001,role=3,dept=7)")
        .contains("user=(user=9001,dept=7,name=合成甲)");
    assertThat(initial.getRequest().isAsyncStarted()).isTrue();
    assertRequestThreadCleared("initial SSE dispatch returned while emitter active");

    emitterRef.get().complete();
    mockMvc.perform(asyncDispatch(initial)).andExpect(status().isOk());
    System.out.println("terminal async dispatch returned: " + contextPresence());
    assertRequestThreadCleared("terminal async dispatch returned");
  }

  private void assertRequestThreadCleared(String stage) {
    assertThat(contextPresence())
        .as("%s 后请求线程必须没有认证身份", stage)
        .isEqualTo("BaseUnit.present=false UserContextHolder.present=false");
  }

  private String contextPresence() {
    return "BaseUnit.present="
        + (BaseUnit.getCurrentRole() != null)
        + " UserContextHolder.present="
        + (UserContextHolder.current() != null);
  }

  private String describeIdentity() {
    RoleAO role = BaseUnit.getCurrentRole();
    UserContext user = UserContextHolder.current();
    return "thread="
        + Thread.currentThread().getName()
        + " baseUnit="
        + (role == null
            ? "null"
            : "(id="
                + role.getId()
                + ",role="
                + role.getRoleId()
                + ",dept="
                + role.getDeptId()
                + ")")
        + " user="
        + (user == null
            ? "null"
            : "(user="
                + user.userId()
                + ",dept="
                + user.deptId()
                + ",name="
                + user.displayName()
                + ")");
  }

  private UserEntity user(Long id, Long roleId, Long deptId, String realName) {
    UserEntity user = new UserEntity();
    user.setId(id);
    user.setRoleId(roleId);
    user.setDeptId(deptId);
    user.setRealName(realName);
    user.setStatus(1);
    return user;
  }

  private String token(Long userId) {
    return JwtUntil.createJWT(TEST_SECRET, 3_600_000L, Map.of("userID", userId));
  }
}
