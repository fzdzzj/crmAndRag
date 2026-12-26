package com.slz.crm.server.service.impl;

import java.time.LocalDateTime;

/** 协助列表用的不可变业务记录摘要值对象。 */
class AssistRecordBrief {

  final String title;

  final String content;

  final LocalDateTime time;

  final Long opportunityId;

  final String opportunityName;

  final Long companyId;

  final Long contactId;

  AssistRecordBrief(
      String title,
      String content,
      LocalDateTime time,
      Long opportunityId,
      String opportunityName,
      Long companyId,
      Long contactId) {
    this.title = title;
    this.content = content;
    this.time = time;
    this.opportunityId = opportunityId;
    this.opportunityName = opportunityName;
    this.companyId = companyId;
    this.contactId = contactId;
  }
}
