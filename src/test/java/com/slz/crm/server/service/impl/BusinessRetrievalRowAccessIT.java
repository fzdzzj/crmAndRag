package com.slz.crm.server.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.slz.crm.common.enumeration.PermissionOperates;
import com.slz.crm.integration.AbstractMySqlIT;
import com.slz.crm.pojo.ao.RoleAO;
import com.slz.crm.pojo.entity.PermissionsEntity;
import com.slz.crm.pojo.entity.SalesOpportunityEntity;
import com.slz.crm.server.mapper.SalesOpportunityMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

@Transactional
@Sql("/init_data.sql")
class BusinessRetrievalRowAccessIT extends AbstractMySqlIT {

  @Autowired private JdbcTemplate jdbc;
  @Autowired private BusinessRetrievalRowAccess access;
  @Autowired private SalesOpportunityMapper opportunities;

  @Test
  void crmReadScopeChangesImmediatelyAfterReassignmentAndSoftDelete() {
    RoleAO reader = new RoleAO();
    reader.setId(3L);
    reader.setRoleId(841L);
    PermissionsEntity permission = new PermissionsEntity();
    permission.setId(PermissionOperates.SALES_VIEW_SALE_OPPORTUNITY.getId());
    reader.setPermissions(List.of(permission));
    Long id = 90841L;
    jdbc.update(
        "INSERT INTO sales_opportunity"
            + " (id, opportunity_name, company_id, stage, owner_id, creator_id, approver_id, is_deleted)"
            + " VALUES (?, 'scope-test', 1, 0, 3, 3, 1, 0)",
        id);

    assertThat(access.visibleIds(reader, "sales_opportunity", List.of(id))).containsExactly(id);

    opportunities.update(
        null,
        new UpdateWrapper<SalesOpportunityEntity>()
            .eq("id", id)
            .set("owner_id", 1L)
            .set("creator_id", 1L));
    assertThat(access.visibleIds(reader, "sales_opportunity", List.of(id))).isEmpty();

    RoleAO administrator = new RoleAO();
    administrator.setId(1L);
    administrator.setRoleId(1L);
    assertThat(access.visibleIds(administrator, "sales_opportunity", List.of(id)))
        .containsExactly(id);

    opportunities.update(
        null, new UpdateWrapper<SalesOpportunityEntity>().eq("id", id).set("is_deleted", true));
    assertThat(access.visibleIds(administrator, "sales_opportunity", List.of(id))).isEmpty();
  }
}
