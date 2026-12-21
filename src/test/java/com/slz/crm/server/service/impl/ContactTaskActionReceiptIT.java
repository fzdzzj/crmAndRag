package com.slz.crm.server.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.slz.crm.common.exiception.BaseException;
import com.slz.crm.common.untils.BaseUnit;
import com.slz.crm.integration.AbstractMySqlIT;
import com.slz.crm.knowledge.ingestion.ContactTaskIngestionService;
import com.slz.crm.pojo.ao.RoleAO;
import com.slz.crm.pojo.vo.AiConfirmResultVO;
import com.slz.crm.server.service.PendingActionService;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

class ContactTaskActionReceiptIT extends AbstractMySqlIT {

  private static final long USER_ID = -601L;
  private static final long ROLE_ID = -601L;
  private static final String PENDING_ID = "PA-contact-task-receipt";

  @Autowired private PendingActionService actions;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private TransactionTemplate transactions;
  @MockitoBean private ContactTaskIngestionService ingestion;

  private boolean addedCreatePermission;
  private boolean addedViewPermission;

  @BeforeEach
  void seed() {
    jdbc.update("INSERT INTO sys_role (id, role_name) VALUES (?, 'Receipt IT')", ROLE_ID);
    jdbc.update(
        "INSERT INTO sys_user (id, password, real_name, role_id) VALUES (?, 'fixture', 'Receipt IT', ?)",
        USER_ID,
        ROLE_ID);
    addedCreatePermission = insertPermission(401, "创建任务");
    addedViewPermission = insertPermission(404, "查看任务");
    jdbc.update(
        "INSERT INTO role_permissions (role_id, permissions_id) VALUES (?, 401), (?, 404)",
        ROLE_ID,
        ROLE_ID);
    LocalDateTime now = LocalDateTime.now();
    jdbc.update(
        "INSERT INTO ai_pending_action"
            + " (pending_id, session_id, user_id, action_type, status, payload, created_time,"
            + " updated_time, expire_time)"
            + " VALUES (?, 1, ?, 'CREATE_CONTACT_TASK', 'PENDING', ?, ?, ?, ?)",
        PENDING_ID,
        USER_ID,
        "{\"assigneeId\":-601,\"taskTitle\":\"商机回执任务\",\"taskType\":\"拜访\"}",
        now,
        now,
        now.plusMinutes(5));

    RoleAO actor = new RoleAO();
    actor.setId(USER_ID);
    actor.setRoleId(ROLE_ID);
    BaseUnit.setCurrentRole(actor);
  }

  @AfterEach
  void cleanFixtures() {
    BaseUnit.removeCurrentId();
    jdbc.update("DELETE FROM ai_pending_action WHERE pending_id = ?", PENDING_ID);
    jdbc.update("DELETE FROM contact_task WHERE creator_id = ?", USER_ID);
    jdbc.update("DELETE FROM role_permissions WHERE role_id = ?", ROLE_ID);
    jdbc.update("DELETE FROM sys_user WHERE id = ?", USER_ID);
    jdbc.update("DELETE FROM sys_role WHERE id = ?", ROLE_ID);
    if (addedCreatePermission) {
      jdbc.update("DELETE FROM permissions WHERE id = 401");
    }
    if (addedViewPermission) {
      jdbc.update("DELETE FROM permissions WHERE id = 404");
    }
  }

  @Test
  void commitsOneTaskAndHidesReceiptWhenCurrentPermissionsChange() {
    AiConfirmResultVO first = actions.confirm(PENDING_ID, USER_ID);
    assertThat(first.getStatus()).isEqualTo("CONFIRMED");
    assertThat(first.getReferences()).hasSize(1);
    Long taskId = first.getReferences().getFirst().getId();
    assertThat(actions.confirm(PENDING_ID, USER_ID).getReferences())
        .extracting(AiConfirmResultVO.ReferenceItem::getId)
        .containsExactly(taskId);
    assertThat(actions.getStatus(PENDING_ID, USER_ID).getReferences())
        .extracting(AiConfirmResultVO.ReferenceItem::getId)
        .containsExactly(taskId);
    assertThat(actions.getStatus(PENDING_ID, 1L)).isNull();
    assertThat(taskIds()).containsExactly(taskId);

    jdbc.update("DELETE FROM role_permissions WHERE role_id = ? AND permissions_id = 404", ROLE_ID);
    assertThat(actions.getStatus(PENDING_ID, USER_ID).getReferences()).isEmpty();
    assertThat(actions.confirm(PENDING_ID, USER_ID).getReferences()).isEmpty();

    jdbc.update("INSERT INTO role_permissions (role_id, permissions_id) VALUES (?, 404)", ROLE_ID);
    jdbc.update("DELETE FROM role_permissions WHERE role_id = ? AND permissions_id = 401", ROLE_ID);
    assertThat(actions.getStatus(PENDING_ID, USER_ID).getReferences()).isEmpty();
    assertThatThrownBy(() -> actions.confirm(PENDING_ID, USER_ID))
        .isInstanceOf(BaseException.class);
  }

  @Test
  void rollsBackTaskAndReceiptTogether() {
    transactions.executeWithoutResult(
        transaction -> {
          assertThat(actions.confirm(PENDING_ID, USER_ID).getStatus()).isEqualTo("CONFIRMED");
          assertThat(taskIds()).hasSize(1);
          transaction.setRollbackOnly();
        });

    assertThat(taskIds()).isEmpty();
    assertThat(actions.getStatus(PENDING_ID, USER_ID).getStatus()).isEqualTo("PENDING");
    assertThat(actions.getStatus(PENDING_ID, USER_ID).getReferences()).isEmpty();
  }

  @Test
  void expiredActionIsSavedWithoutCreatingTask() {
    jdbc.update(
        "UPDATE ai_pending_action SET expire_time = ? WHERE pending_id = ?",
        LocalDateTime.now().minusMinutes(1),
        PENDING_ID);
    assertThatThrownBy(() -> actions.confirm(PENDING_ID, USER_ID))
        .isInstanceOf(BaseException.class)
        .hasMessageContaining("超时");

    assertThat(actions.confirm(PENDING_ID, USER_ID).getStatus()).isEqualTo("EXPIRED");
    assertThat(actions.getStatus(PENDING_ID, USER_ID).getStatus()).isEqualTo("EXPIRED");
    assertThat(taskIds()).isEmpty();
  }

  @Test
  void deletedTaskAndLegacyReceiptKeepStatusWithoutReference() {
    Long taskId = actions.confirm(PENDING_ID, USER_ID).getReferences().getFirst().getId();
    jdbc.update("DELETE FROM contact_task WHERE id = ?", taskId);
    assertThat(actions.confirm(PENDING_ID, USER_ID).getReferences()).isEmpty();
    assertThat(actions.getStatus(PENDING_ID, USER_ID).getReferences()).isEmpty();

    jdbc.update(
        "UPDATE ai_pending_action SET result = ? WHERE pending_id = ?",
        "{\"created\":\"contactTask\"}",
        PENDING_ID);
    AiConfirmResultVO legacy = actions.confirm(PENDING_ID, USER_ID);
    assertThat(legacy.getStatus()).isEqualTo("CONFIRMED");
    assertThat(legacy.getReferences()).isEmpty();
    assertThat(taskIds()).isEmpty();
  }

  private boolean insertPermission(int id, String name) {
    return jdbc.update(
            "INSERT IGNORE INTO permissions (id, permissions_name) VALUES (?, ?)", id, name)
        == 1;
  }

  private List<Long> taskIds() {
    return jdbc.queryForList(
        "SELECT id FROM contact_task WHERE creator_id = ?", Long.class, USER_ID);
  }
}
