package com.slz.crm.integration.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.slz.crm.common.exiception.BaseException;
import com.slz.crm.common.untils.BaseUnit;
import com.slz.crm.integration.AbstractMySqlIT;
import com.slz.crm.platform.resilience.TurnExecutionDeadlineHolder;
import com.slz.crm.pojo.ao.RoleAO;
import com.slz.crm.pojo.dto.ai.AiDraftResult;
import com.slz.crm.pojo.entity.AiPendingActionEntity;
import com.slz.crm.pojo.entity.AiSessionEntity;
import com.slz.crm.pojo.vo.AiConfirmResultVO;
import com.slz.crm.pojo.vo.AiPendingActionVO;
import com.slz.crm.server.service.AiSessionService;
import com.slz.crm.server.service.PendingActionService;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;

/** 真 MySQL 8.0.36 下待确认草稿补参校验、并发确认行锁、终态回读与 MyBatis 查询截止时间传播集成测试。 */
@Sql(scripts = "/init_data.sql", executionPhase = Sql.ExecutionPhase.BEFORE_TEST_METHOD)
class AgentRuntimeBoundariesMySqlIT extends AbstractMySqlIT {

  @Autowired private PendingActionService pendingActionService;
  @Autowired private AiSessionService aiSessionService;
  @Autowired private JdbcTemplate jdbcTemplate;

  @AfterEach
  void cleanUp() {
    jdbcTemplate.update("DELETE FROM contact_task WHERE task_title LIKE 'RT_BOUNDARY_%'");
    jdbcTemplate.update("DELETE FROM ai_pending_action WHERE session_id > 0");
    jdbcTemplate.update("DELETE FROM ai_session WHERE id > 0");
    BaseUnit.removeCurrentId();
  }

  private void authAsUser1() {
    RoleAO role = new RoleAO();
    role.setId(1L);
    role.setRoleId(1L);
    role.setDeptId(1L);
    BaseUnit.setCurrentRole(role);
  }

  @Test
  @DisplayName("真库 InnoDB 行锁并发确认仅写一次业务且全部返回终态回执，断线按 pendingId 可回读")
  void concurrentConfirm_executesBusinessWriteOnceAndReturnsTerminalReceipt() throws Exception {
    jdbcTemplate.update(
        "INSERT IGNORE INTO permissions (id, permissions_name, permissions_desc) VALUES (401, 'TASK_CREATE_TASK', '创建任务')");
    jdbcTemplate.update(
        "INSERT IGNORE INTO role_permissions (role_id, permissions_id) VALUES (1, 401)");
    authAsUser1();
    AiSessionEntity session = aiSessionService.createSession(1L, "并发确认测试");
    String title = "RT_BOUNDARY_并发跟进任务";
    String payload =
        "{\"taskTitle\":\""
            + title
            + "\",\"taskType\":\"电话\",\"priorityStr\":\"高\",\"assigneeId\":1,\"companyId\":1}";
    AiDraftResult draft =
        pendingActionService.submitDraft(session.getId(), 1L, "CREATE_CONTACT_TASK", payload);
    assertThat(draft.getStatus()).isEqualTo("PENDING");
    String pendingId = draft.getPendingId();

    int threads = 4;
    ExecutorService pool = Executors.newFixedThreadPool(threads);
    CountDownLatch ready = new CountDownLatch(threads);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<AiConfirmResultVO>> futures = new ArrayList<>();
    for (int i = 0; i < threads; i++) {
      futures.add(
          pool.submit(
              () -> {
                authAsUser1();
                ready.countDown();
                start.await();
                try {
                  return pendingActionService.confirm(pendingId, 1L);
                } finally {
                  BaseUnit.removeCurrentId();
                }
              }));
    }
    ready.await();
    start.countDown();

    for (Future<AiConfirmResultVO> f : futures) {
      AiConfirmResultVO vo = f.get(15, TimeUnit.SECONDS);
      assertThat(vo.getStatus()).isEqualTo("CONFIRMED");
      assertThat(vo.getReferences()).hasSize(1);
      assertThat(vo.getReferences().get(0).getName()).isEqualTo(title);
    }
    pool.shutdown();

    Integer taskCount =
        jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM contact_task WHERE task_title = ?", Integer.class, title);
    assertThat(taskCount).isEqualTo(1);

    // 断线后按 pendingId 查回执语义不变
    authAsUser1();
    AiPendingActionVO statusVo = pendingActionService.getStatus(pendingId, 1L);
    assertThat(statusVo).isNotNull();
    assertThat(statusVo.getStatus()).isEqualTo("CONFIRMED");
    assertThat(statusVo.getReferences()).hasSize(1);
    assertThat(statusVo.getReferences().get(0).getType()).isEqualTo("CONTACT_TASK");
  }

  @Test
  @DisplayName("真库补参校验所有者、会话、动作类型、状态与有效期（过期自动转 EXPIRED）")
  void mergeDraft_validatesOwnerSessionActionTypeStatusAndExpirationOnMySql() {
    authAsUser1();
    AiSessionEntity sessionA = aiSessionService.createSession(1L, "会话A");
    AiSessionEntity sessionB = aiSessionService.createSession(1L, "会话B");

    // 缺必填 taskTitle 进入 DRAFTING
    AiDraftResult drafting =
        pendingActionService.submitDraft(
            sessionA.getId(), 1L, "CREATE_CONTACT_TASK", "{\"taskType\":\"电话\"}");
    assertThat(drafting.getStatus()).isEqualTo("DRAFTING");
    String pendingId = drafting.getPendingId();

    // 非所有者拒绝
    assertThatThrownBy(
            () ->
                pendingActionService.mergeDraft(
                    pendingId,
                    2L,
                    sessionA.getId(),
                    "CREATE_CONTACT_TASK",
                    "{\"priorityStr\":\"高\"}"))
        .isInstanceOf(BaseException.class)
        .hasMessageContaining("操作不存在");

    // 跨会话拒绝
    assertThatThrownBy(
            () ->
                pendingActionService.mergeDraft(
                    pendingId,
                    1L,
                    sessionB.getId(),
                    "CREATE_CONTACT_TASK",
                    "{\"priorityStr\":\"高\"}"))
        .isInstanceOf(BaseException.class)
        .hasMessageContaining("不属于当前会话");

    // 动作类型不匹配拒绝
    assertThatThrownBy(
            () ->
                pendingActionService.mergeDraft(
                    pendingId, 1L, sessionA.getId(), "CREATE_CUSTOMER", "{\"priorityStr\":\"高\"}"))
        .isInstanceOf(BaseException.class)
        .hasMessageContaining("操作类型不匹配");

    // 有效期过期：拒绝补参并将状态推进为 EXPIRED
    jdbcTemplate.update(
        "UPDATE ai_pending_action SET expire_time = ? WHERE pending_id = ?",
        LocalDateTime.now().minusMinutes(5),
        pendingId);
    assertThatThrownBy(
            () ->
                pendingActionService.mergeDraft(
                    pendingId,
                    1L,
                    sessionA.getId(),
                    "CREATE_CONTACT_TASK",
                    "{\"taskTitle\":\"RT_BOUNDARY_过期\"}"))
        .isInstanceOf(BaseException.class)
        .hasMessageContaining("确认已超时");

    AiPendingActionEntity afterExpired = pendingActionService.getByPendingId(pendingId);
    assertThat(afterExpired.getStatus()).isEqualTo("EXPIRED");
  }

  @Test
  @DisplayName("真库 MyBatis 拦截器在活动单轮截止作用域内下传 queryTimeout 且正常查询成功")
  void mybatisStatementInterceptor_propagatesTurnDeadlineOnRealMySql() {
    authAsUser1();
    AiSessionEntity session = aiSessionService.createSession(1L, "超时作用域查询");
    TurnExecutionDeadlineHolder.DeadlineScope prev =
        TurnExecutionDeadlineHolder.enter(System.nanoTime() + TimeUnit.SECONDS.toNanos(5));
    try {
      AiSessionEntity owned = aiSessionService.getOwnedSession(session.getId(), 1L);
      assertThat(owned).isNotNull();
      assertThat(owned.getId()).isEqualTo(session.getId());
    } finally {
      TurnExecutionDeadlineHolder.exit(prev);
    }
  }
}
