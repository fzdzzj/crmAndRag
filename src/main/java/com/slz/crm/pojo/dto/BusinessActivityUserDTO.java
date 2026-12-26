package com.slz.crm.pojo.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDateTime;
import lombok.Data;

/** 商业活动用户关联数据传输对象 */
@Data
public class BusinessActivityUserDTO {
  /** 关联ID */
  private Long id;

  /** 联系人角色 */
  private String contactRole;

  /** 商业活动ID */
  private Long activityId;

  /** 用户ID（必填，避免空值传至下游比对或库约束才报错） */
  @NotNull(message = "用户ID不能为空")
  private Long userId;

  /** 用户角色 */
  private String userRole;

  /** 创建人ID */
  private Long creatorId;

  /** 创建时间 */
  @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
  private LocalDateTime createTime;
}
