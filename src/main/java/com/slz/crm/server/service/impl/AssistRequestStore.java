package com.slz.crm.server.service.impl;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.slz.crm.pojo.dto.AssistApplyItem;
import com.slz.crm.pojo.entity.AssistRequestEntity;
import com.slz.crm.pojo.vo.AssistVO;
import java.io.Serializable;
import java.util.Collection;
import java.util.List;

/**
 * 协助记录持久化接口：供同包协作类在主服务已开启的事务内读写记录，不另开事务。
 *
 * <p>因主服务继承 MyBatis-Plus {@code ServiceImpl} 的 default 方法无法直接实现该接口，由 {@link
 * AssistRequestStoreAdapter} 显式转交。
 */
public interface AssistRequestStore {

  // ===== 持久化能力（与 MyBatis-Plus IService 上的同名方法一一对应） =====

  List<AssistRequestEntity> list(Wrapper<AssistRequestEntity> query);

  AssistRequestEntity getById(Serializable id);

  boolean save(AssistRequestEntity entity);

  boolean updateById(AssistRequestEntity entity);

  boolean updateBatchById(Collection<AssistRequestEntity> entities);

  boolean removeByIds(Collection<?> ids);

  boolean remove(Wrapper<AssistRequestEntity> query);

  long count(Wrapper<AssistRequestEntity> query);

  // ===== 主类入口回调 =====
  // 以下 4 个方法在拆分前是主类内部的自我调用（createAssists / listAssistsByRecords /
  // listAssistsByRecord / requirePendingAssistSource）。转由本接口回调，是为了让跨类调用与
  // 拆分前的自我调用在调用图上一一对应：既有单测对这几个入口的 stub 与 verify 仍然成立，
  // 事务语义也不变（回调同样不经过 Spring 代理）。

  void createAssists(
      String modelName, Long recordId, Long applicantId, List<AssistApplyItem> applyList);

  List<AssistVO> listAssistsByRecords(String modelName, List<Long> recordIds);

  List<AssistVO> listAssistsByRecord(String modelName, Long recordId);

  AssistRequestEntity requirePendingAssistSource(
      Long assistId, String expectedModelName, Long userId);
}
