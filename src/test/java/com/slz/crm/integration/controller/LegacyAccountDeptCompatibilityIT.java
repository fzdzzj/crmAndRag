package com.slz.crm.integration.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.slz.crm.integration.AbstractMySqlIT;
import com.slz.crm.integration.RoleTokenSupport;
import com.slz.crm.integration.TestRole;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * 旧账号缺部门认证兼容回归：真实 MVC 拦截器链 + MySQL sys_user.dept_id 可空夹具。
 *
 * <p>init_data.sql 的旧账号 1/2/3 故意保持 dept_id NULL，作为原 CRM 角色/端点权限仍生效的回归证据；
 * 用例内另种正常部门账号对照，禁止改写共享夹具补填部门。
 */
@AutoConfigureMockMvc
@Transactional
@Sql(scripts = "/init_data.sql", executionPhase = Sql.ExecutionPhase.BEFORE_TEST_METHOD)
class LegacyAccountDeptCompatibilityIT extends AbstractMySqlIT {

  private static final String PASSWORD = "e10adc3949ba59abbe56e057f20f883e";

  @Autowired private MockMvc mockMvc;

  @Autowired private JdbcTemplate jdbcTemplate;

  @Test
  @DisplayName("旧夹具保留 init_data.sql 的无部门旧账号 1/2/3 作为回归证据")
  void legacyFixtureKeepsNoDeptAccounts() {
    Integer count =
        jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM sys_user WHERE id IN (1, 2, 3) AND dept_id IS NULL",
            Integer.class);
    assertEquals(3, count);
  }

  @Test
  @DisplayName("缺部门旧超管保持原超管权限")
  void legacyAdminWithoutDeptKeepsAdminPermission() throws Exception {
    mockMvc
        .perform(get("/permission/list").header("token", RoleTokenSupport.tokenOf(TestRole.ADMIN)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(1));
  }

  @Test
  @DisplayName("缺部门与正常部门普通账号按同一原角色端点权限允许/拒绝")
  void missingAndNormalDeptUsersShareRoleAllowAndDeny() throws Exception {
    seedRole(31L, "legacy-grant", true);
    seedRole(32L, "legacy-deny", false);
    seedUser(601L, 31L, null, "legacy-grant-no-dept");
    seedUser(602L, 31L, 1L, "legacy-grant-normal-dept");
    seedUser(603L, 32L, null, "legacy-deny-no-dept");
    seedUser(604L, 32L, 1L, "legacy-deny-normal-dept");

    assertPermissionList(601L, 1);
    assertPermissionList(602L, 1);
    assertPermissionList(603L, 12002);
    assertPermissionList(604L, 12002);
  }

  @Test
  @DisplayName("真实无效 Token 与不存在用户 token 拒为 10003，不进入权限闸")
  void invalidTokensRejectedWithTokenInvalid() throws Exception {
    mockMvc
        .perform(get("/permission/list").header("token", "not.a.valid.jwt"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(10003));
    mockMvc
        .perform(get("/permission/list").header("token", RoleTokenSupport.tokenOfUserId(999999L)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(10003));
  }

  private void assertPermissionList(long userId, int expectedCode) throws Exception {
    mockMvc
        .perform(get("/permission/list").header("token", RoleTokenSupport.tokenOfUserId(userId)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(expectedCode));
  }

  private void seedRole(long roleId, String roleName, boolean grantAssignPermission) {
    jdbcTemplate.update(
        "INSERT INTO sys_role (id, role_name, role_desc, create_time) VALUES (?, ?, ?, NOW())",
        roleId,
        roleName,
        "旧账号缺部门兼容回归角色");
    if (grantAssignPermission) {
      jdbcTemplate.update(
          "INSERT IGNORE INTO permissions (id, permissions_name, permissions_desc) "
              + "VALUES (606, 'SYSTEM_ASSIGN_PERMISSION', '分配权限')");
      jdbcTemplate.update(
          "INSERT INTO role_permissions (role_id, permissions_id) VALUES (?, 606)", roleId);
    }
  }

  private void seedUser(long userId, long roleId, Long deptId, String realName) {
    jdbcTemplate.update(
        "INSERT INTO sys_user (id, password, real_name, phone, email, dept_id, role_id, status, create_time) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, 1, NOW())",
        userId,
        PASSWORD,
        realName,
        "139" + String.format("%08d", userId),
        "legacy-" + userId + "@slz.test",
        deptId,
        roleId);
  }
}
