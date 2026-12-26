package com.slz.crm.server.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.slz.crm.pojo.entity.ApprovalAttachmentEntity;
import java.util.Objects;

/** 协助历史快照 JSON 匹配协作类：递归判定附件是否出现在冻结快照中，解析失败或缺少快照按无权限处理。 */
class AttachmentSnapshotMatcher {

  private final ObjectMapper objectMapper;

  AttachmentSnapshotMatcher(ObjectMapper objectMapper) {
    this.objectMapper = objectMapper;
  }

  /** 解析快照 JSON 并检查附件归属；解析失败或无快照返回 false（fail-closed）。 */
  @SuppressWarnings("PMD.AvoidCatchingGenericException") // 快照解析+递归匹配多源，解析失败按无权限处理防例外放权
  boolean contains(String snapshot, ApprovalAttachmentEntity attachment) {
    boolean result = false;
    if (snapshot != null && !snapshot.isBlank()) {
      try {
        result = containsAttachment(objectMapper.readTree(snapshot), attachment);
      } catch (Exception exception) {
        result = false;
      }
    }
    return result;
  }

  /** 递归遍历快照匹配附件 ID，并校验存在的 modelName/recordId（兼容缺少后两项的早期快照）。 */
  private boolean containsAttachment(JsonNode node, ApprovalAttachmentEntity attachment) {
    boolean matched = false;
    if (node != null
        && node.isObject()
        && node.has("attachmentId")
        && node.get("attachmentId").canConvertToLong()
        && Objects.equals(node.get("attachmentId").longValue(), attachment.getId())) {
      String snapshotModelName =
          node.hasNonNull("modelName") ? node.get("modelName").asText() : null;
      String snapshotRecordId = node.hasNonNull("recordId") ? node.get("recordId").asText() : null;
      matched =
          (snapshotModelName == null
                  || Objects.equals(snapshotModelName, attachment.getModelName()))
              && (snapshotRecordId == null
                  || Objects.equals(snapshotRecordId, String.valueOf(attachment.getAndId())));
    }
    if (!matched && node != null && node.isContainerNode()) {
      for (JsonNode child : node) {
        if (containsAttachment(child, attachment)) {
          matched = true;
          break;
        }
      }
    }
    return matched;
  }
}
