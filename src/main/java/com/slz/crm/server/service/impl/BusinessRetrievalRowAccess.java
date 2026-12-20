package com.slz.crm.server.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.slz.crm.common.enumeration.DataScopeLevel;
import com.slz.crm.common.enumeration.PermissionOperates;
import com.slz.crm.pojo.ao.RoleAO;
import com.slz.crm.pojo.entity.UserEntity;
import com.slz.crm.server.mapper.BusinessActivityMapper;
import com.slz.crm.server.mapper.ContactTaskMapper;
import com.slz.crm.server.mapper.ContractMapper;
import com.slz.crm.server.mapper.CustomerCompanyMapper;
import com.slz.crm.server.mapper.SalesOpportunityMapper;
import com.slz.crm.server.mapper.UserMapper;
import com.slz.crm.server.service.AssistRequestService;
import com.slz.crm.server.service.DataScopeService;
import com.slz.crm.server.service.PermissionService;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 在 CRM 库中批量校验召回候选的当前可见性。 */
@Component
@RequiredArgsConstructor
public class BusinessRetrievalRowAccess {

  private final UserMapper userMapper;
  private final CustomerCompanyMapper customers;
  private final BusinessActivityMapper activities;
  private final SalesOpportunityMapper opportunities;
  private final ContractMapper contracts;
  private final ContactTaskMapper tasks;
  private final DataScopeService dataScopeService;
  private final PermissionService permissionService;
  private final AssistRequestService assistRequestService;

  public RoleAO currentRole(Long userId) {
    UserEntity user = userMapper.selectById(userId);
    RoleAO role = null;
    if (user != null && Integer.valueOf(1).equals(user.getStatus()) && user.getRoleId() != null) {
      role = new RoleAO();
      role.setId(userId);
      role.setRoleId(user.getRoleId());
      role.setDeptId(user.getDeptId());
      if (!isAdmin(role)) {
        role.setPermissions(permissionService.getPermissionList(user.getRoleId()));
      }
    }
    return role;
  }

  public Set<Long> visibleIds(RoleAO role, String resource, List<Long> ids) {
    return role == null || ids.isEmpty()
        ? Set.of()
        : switch (resource) {
          case BusinessRetrievalService.CUSTOMER_RESOURCE_TYPE ->
              query(customers, role, resource, ids, PermissionOperates.CUSTOMER_VIEW_COMPANY);
          case BusinessRetrievalService.BUSINESS_ACTIVITY_RESOURCE_TYPE ->
              query(
                  activities, role, resource, ids, PermissionOperates.SALES_VIEW_BUSINESS_ACTIVITY);
          case BusinessRetrievalService.SALES_OPPORTUNITY_RESOURCE_TYPE ->
              query(
                  opportunities,
                  role,
                  resource,
                  ids,
                  PermissionOperates.SALES_VIEW_SALE_OPPORTUNITY);
          case BusinessRetrievalService.CONTRACT_RESOURCE_TYPE ->
              query(contracts, role, resource, ids, PermissionOperates.SALES_VIEW_CONTRACT);
          case BusinessRetrievalService.CONTACT_TASK_RESOURCE_TYPE ->
              query(tasks, role, resource, ids, PermissionOperates.TASK_VIEW_TASK);
          default -> Set.of();
        };
  }

  private <T> Set<Long> query(
      BaseMapper<T> mapper, RoleAO role, String resource, List<Long> ids, PermissionOperates read) {
    boolean admin = isAdmin(role);
    Set<Long> result = Set.of();
    if (admin || (role.hasPermission(read) && hasScope(role, resource))) {
      QueryWrapper<T> wrapper = new QueryWrapper<T>().select("id").in("id", ids);
      if (BusinessRetrievalService.CUSTOMER_RESOURCE_TYPE.equals(resource)
          || BusinessRetrievalService.SALES_OPPORTUNITY_RESOURCE_TYPE.equals(resource)) {
        wrapper.eq("is_deleted", false);
      }
      if (!admin) {
        dataScopeService.addDataScopeCondition(wrapper, role, resource);
        restrictToDetailParticipants(wrapper, role.getId(), resource);
      }
      result = Set.copyOf(mapper.<Long>selectObjs(wrapper));
    }
    return result;
  }

  private boolean hasScope(RoleAO role, String resource) {
    return DataScopeLevel.fromCode(dataScopeService.getHighestDataScopeLevel(role, resource))
        != DataScopeLevel.NONE;
  }

  private void restrictToDetailParticipants(QueryWrapper<?> wrapper, Long userId, String resource) {
    if (BusinessRetrievalService.BUSINESS_ACTIVITY_RESOURCE_TYPE.equals(resource)) {
      Set<Long> assists = assistRequestService.getRelatedRecordIdsByUser(resource, userId);
      wrapper.and(
          detail ->
              detail
                  .eq("creator_id", userId)
                  .or()
                  .exists(
                      "SELECT 1 FROM business_activity_user participant"
                          + " WHERE participant.activity_id = business_activity.id"
                          + " AND participant.user_id = {0}",
                      userId)
                  .or(!assists.isEmpty(), shared -> shared.in("id", assists)));
    } else if (BusinessRetrievalService.CONTACT_TASK_RESOURCE_TYPE.equals(resource)) {
      Set<Long> assists = assistRequestService.getRelatedRecordIdsByUser(resource, userId);
      wrapper.and(
          detail ->
              detail
                  .eq("creator_id", userId)
                  .or()
                  .eq("assignee_id", userId)
                  .or()
                  .eq("assigner_id", userId)
                  .or(!assists.isEmpty(), shared -> shared.in("id", assists)));
    }
  }

  private boolean isAdmin(RoleAO role) {
    return Long.valueOf(1).equals(role.getRoleId());
  }
}
