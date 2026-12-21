package com.slz.crm.server.service.impl;

import com.slz.crm.common.enumeration.DataScopeLevel;
import com.slz.crm.platform.contract.UserContext;
import com.slz.crm.platform.contract.VectorSearchHit;
import com.slz.crm.pojo.ao.RoleAO;
import com.slz.crm.server.service.DataScopeService;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;

/** 按实体核对候选身份、召回范围与 CRM 当前可读行。 */
@RequiredArgsConstructor
class BusinessRetrievalScopeSupport {

  private final DataScopeService dataScopeService;
  private final BusinessRetrievalRowAccess rowAccess;

  DataScopeLevel resolveLevel(UserContext user, String resourceType) {
    RoleAO role = new RoleAO();
    role.setId(user.userId());
    role.setRoleId(user.roleId());
    role.setDeptId(user.deptId());
    return DataScopeLevel.fromCode(dataScopeService.getHighestDataScopeLevel(role, resourceType));
  }

  boolean isScoped(DataScopeLevel level) {
    return level != DataScopeLevel.NONE;
  }

  List<VectorSearchHit> validateCandidates(
      List<VectorSearchHit> hits,
      UserContext user,
      String entityType,
      String resource,
      DataScopeLevel level) {
    List<VectorSearchHit> typed =
        hits.stream().filter(hit -> isCandidate(hit, entityType)).toList();
    if (!typed.isEmpty() && (level == DataScopeLevel.SELF || level == DataScopeLevel.TAGE)) {
      Set<Long> grants =
          new HashSet<>(
              dataScopeService.getSharedResourceIds(user.userId(), user.roleId(), resource));
      if (level == DataScopeLevel.TAGE) {
        grants.addAll(dataScopeService.getTageResourceIds(user.roleId(), resource));
      }
      typed =
          typed.stream()
              .filter(
                  hit ->
                      user.userId().equals(readId(hit.metadata().get("ownerUserId")))
                          || grants.contains(resourceId(hit)))
              .toList();
    }
    return typed;
  }

  List<VectorSearchHit> filterLiveRows(
      Map<String, List<VectorSearchHit>> candidates, UserContext user) {
    List<VectorSearchHit> visible = new ArrayList<>();
    if (!candidates.isEmpty()) {
      RoleAO role = rowAccess.currentRole(user.userId());
      if (role != null) {
        candidates.forEach((resource, hits) -> addVisible(visible, resource, hits, role));
      }
    }
    return visible;
  }

  private void addVisible(
      List<VectorSearchHit> visible, String resource, List<VectorSearchHit> hits, RoleAO role) {
    List<Long> ids = hits.stream().map(this::resourceId).distinct().toList();
    Set<Long> accessible = rowAccess.visibleIds(role, resource, ids);
    hits.stream().filter(hit -> accessible.contains(resourceId(hit))).forEach(visible::add);
  }

  private boolean isCandidate(VectorSearchHit hit, String entityType) {
    boolean valid = false;
    if (hit != null
        && hit.metadata() != null
        && entityType.equals(hit.metadata().get("entityType"))) {
      Long id = resourceId(hit);
      valid = id != null && id > 0 && (entityType + ":" + id).equals(hit.documentId());
    }
    return valid;
  }

  private Long resourceId(VectorSearchHit hit) {
    return readId(hit.metadata().get("resourceId"));
  }

  private Long readId(Object id) {
    Long result = null;
    if (id != null) {
      try {
        result = Long.valueOf(String.valueOf(id));
      } catch (NumberFormatException ignored) {
        result = null;
      }
    }
    return result;
  }
}
