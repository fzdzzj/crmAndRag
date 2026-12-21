package com.slz.crm.server.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.slz.crm.common.enumeration.PermissionOperates;
import com.slz.crm.common.exiception.BaseException;
import com.slz.crm.common.untils.BaseUnit;
import com.slz.crm.pojo.ao.RoleAO;
import com.slz.crm.pojo.entity.AiPendingActionEntity;
import com.slz.crm.pojo.entity.UserEntity;
import com.slz.crm.pojo.vo.AiConfirmResultVO;
import com.slz.crm.pojo.vo.ContactTaskVO;
import com.slz.crm.server.ai.AiReferenceCollector;
import com.slz.crm.server.ai.enums.ActionTypeEnum;
import com.slz.crm.server.ai.enums.PendingActionStatus;
import com.slz.crm.server.mapper.UserMapper;
import com.slz.crm.server.service.ContactTaskService;
import com.slz.crm.server.service.PermissionService;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 按当前跟进任务详情权限恢复已提交动作的回执。 */
@Component
@RequiredArgsConstructor
class PendingActionReceiptSupport {

  private static final String HANDLED_RESULT = "{\"message\":\"操作已处理\"}";

  private final ObjectMapper objectMapper;
  private final UserMapper userMapper;
  private final PermissionService permissionService;
  private final ContactTaskService contactTaskService;

  AiConfirmResultVO terminalResult(
      AiPendingActionEntity entity, PendingActionStatus status, Long userId) {
    AiConfirmResultVO result;
    if (status == PendingActionStatus.CONFIRMED) {
      PendingActionGuards.requirePermission(entity.getActionType(), userId, permissionService);
      result =
          confirmedResult(
              entity.getActionType(),
              Objects.toString(entity.getResult(), HANDLED_RESULT),
              List.of(),
              userId);
    } else {
      result =
          PendingActionPayloadSupport.toConfirmResult(status.getValue(), HANDLED_RESULT, List.of());
    }
    return result;
  }

  AiConfirmResultVO confirmedResult(
      String actionType,
      String result,
      List<AiReferenceCollector.Reference> references,
      Long userId) {
    if (ActionTypeEnum.CREATE_CONTACT_TASK.getValue().equals(actionType)) {
      references = readContactTask(result, userId);
      // 任务 ID 由动态鉴权的引用返回，内部保存的原始结果不直接出站。
      result = "{\"created\":\"contactTask\"}";
    }
    return PendingActionPayloadSupport.toConfirmResult(
        PendingActionStatus.CONFIRMED.getValue(), result, references);
  }

  List<AiConfirmResultVO.ReferenceItem> readStatusReferences(
      AiPendingActionEntity entity, Long userId) {
    List<AiConfirmResultVO.ReferenceItem> references = List.of();
    if (PendingActionStatus.CONFIRMED.getValue().equals(entity.getStatus())
        && ActionTypeEnum.CREATE_CONTACT_TASK.getValue().equals(entity.getActionType())) {
      try {
        PendingActionGuards.requirePermission(entity.getActionType(), userId, permissionService);
        references =
            PendingActionPayloadSupport.toReferenceItems(
                readContactTask(entity.getResult(), userId));
      } catch (BaseException ignored) {
        references = List.of();
      }
    }
    return references;
  }

  private List<AiReferenceCollector.Reference> readContactTask(String resultJson, Long userId) {
    Long taskId = readTaskId(resultJson);
    List<AiReferenceCollector.Reference> references = List.of();
    if (taskId != null && taskId > 0) {
      try {
        if (canViewTask(userId)) {
          ContactTaskVO task = contactTaskService.getById(taskId);
          references =
              List.of(
                  new AiReferenceCollector.Reference("CONTACT_TASK", taskId, task.getTaskTitle()));
        }
      } catch (BaseException ignored) {
        references = List.of();
      }
    }
    return references;
  }

  private boolean canViewTask(Long userId) {
    RoleAO actor = BaseUnit.getCurrentRole();
    UserEntity user =
        actor != null && Objects.equals(actor.getId(), userId)
            ? userMapper.selectById(userId)
            : null;
    return user != null
        && Integer.valueOf(1).equals(user.getStatus())
        && (Long.valueOf(1).equals(user.getRoleId())
            || permissionService.hasPermission(userId, PermissionOperates.TASK_VIEW_TASK));
  }

  private Long readTaskId(String resultJson) {
    Long result = null;
    if (resultJson != null) {
      try {
        JsonNode stored = objectMapper.readTree(resultJson);
        String taskId = stored == null ? "" : stored.path("taskId").asText();
        result = taskId.isEmpty() ? null : Long.valueOf(taskId);
      } catch (JsonProcessingException | NumberFormatException ignored) {
        result = null;
      }
    }
    return result;
  }
}
