package com.slz.crm.platform.config.audit;

import com.slz.crm.platform.audit.GovernanceAuditEvent;
import com.slz.crm.platform.audit.GovernanceAuditRecorder;
import com.slz.crm.platform.audit.GovernanceAuditResult;
import org.springframework.stereotype.Component;

/** 将动态配置变更事件转接到平台治理审计流（{@code platform_governance_audit}），其中敏感值已由服务层掩码。 */
@Component
public class GovernanceDynamicConfigAuditRecorder implements DynamicConfigAuditRecorder {

  /** 治理审计事件类型前缀，与配额调整/清理等治理动作并列区分。 */
  private static final String EVENT_TYPE_PREFIX = "DYNAMIC_CONFIG_";

  /** 目标类型：动态配置项。 */
  private static final String TARGET_TYPE = "DYNAMIC_CONFIG";

  private final GovernanceAuditRecorder governanceAuditRecorder;

  public GovernanceDynamicConfigAuditRecorder(GovernanceAuditRecorder governanceAuditRecorder) {
    this.governanceAuditRecorder = governanceAuditRecorder;
  }

  @Override
  public void record(DynamicConfigAuditEvent event) {
    governanceAuditRecorder.record(
        new GovernanceAuditEvent(
            EVENT_TYPE_PREFIX + event.operationType(),
            event.operatorRef(),
            TARGET_TYPE,
            event.key(),
            event.operationType(),
            GovernanceAuditResult.SUCCESS,
            buildDetail(event)));
  }

  /**
   * 组装扩展信息（键值串，非 JSON，规避值内含引号导致的转义问题；值已掩码）。
   *
   * @param event 配置审计事件
   * @return 供治理审计 detail 列存储的可读串
   */
  private String buildDetail(DynamicConfigAuditEvent event) {
    return "namespace="
        + nullToEmpty(event.namespace())
        + "; operatorName="
        + nullToEmpty(event.operatorName())
        + "; old="
        + nullToEmpty(event.oldValue())
        + "; new="
        + nullToEmpty(event.newValue())
        + "; remark="
        + nullToEmpty(event.remark());
  }

  private String nullToEmpty(String value) {
    return value == null ? "" : value;
  }
}
