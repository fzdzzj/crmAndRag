package com.slz.crm.server.ai.insight;

/** 客户健康等级枚举：按分数确定性映射为 EXCELLENT(≥85) / HEALTHY(≥70) / WARNING(≥50) / CRITICAL(&lt;50)。 */
public enum CustomerInsightHealthLevel {
  EXCELLENT,
  HEALTHY,
  WARNING,
  CRITICAL;

  /**
   * 健康分 → 健康等级。
   *
   * @param score 0~100 的确定性健康分
   * @return 对应等级（越界分按最近边界归类）
   */
  public static CustomerInsightHealthLevel of(int score) {
    CustomerInsightHealthLevel result;
    if (score >= 85) {
      result = EXCELLENT;
    } else if (score >= 70) {
      result = HEALTHY;
    } else if (score >= 50) {
      result = WARNING;
    } else {
      result = CRITICAL;
    }
    return result;
  }
}
