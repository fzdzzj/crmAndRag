package com.slz.crm.server.service.impl;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.slz.crm.pojo.dto.AssistApplyItem;
import com.slz.crm.pojo.entity.AssistRequestEntity;
import com.slz.crm.pojo.vo.AssistVO;
import java.io.Serializable;
import java.util.Collection;
import java.util.List;

/** {@link AssistRequestStore} 适配器：持有主服务目标对象并转交持久化与内部回调，复用入口方法的事务而不通过 Spring 代理重入。 */
final class AssistRequestStoreAdapter implements AssistRequestStore {

  private final AssistRequestServiceImpl target;

  AssistRequestStoreAdapter(AssistRequestServiceImpl target) {
    this.target = target;
  }

  @Override
  public List<AssistRequestEntity> list(Wrapper<AssistRequestEntity> query) {
    return target.list(query);
  }

  @Override
  public AssistRequestEntity getById(Serializable id) {
    return target.getById(id);
  }

  @Override
  public boolean save(AssistRequestEntity entity) {
    return target.save(entity);
  }

  @Override
  public boolean updateById(AssistRequestEntity entity) {
    return target.updateById(entity);
  }

  @Override
  public boolean updateBatchById(Collection<AssistRequestEntity> entities) {
    return target.updateBatchById(entities);
  }

  @Override
  public boolean removeByIds(Collection<?> ids) {
    return target.removeByIds(ids);
  }

  @Override
  public boolean remove(Wrapper<AssistRequestEntity> query) {
    return target.remove(query);
  }

  @Override
  public long count(Wrapper<AssistRequestEntity> query) {
    return target.count(query);
  }

  @Override
  public void createAssists(
      String modelName, Long recordId, Long applicantId, List<AssistApplyItem> applyList) {
    target.createAssists(modelName, recordId, applicantId, applyList);
  }

  @Override
  public List<AssistVO> listAssistsByRecords(String modelName, List<Long> recordIds) {
    return target.listAssistsByRecords(modelName, recordIds);
  }

  @Override
  public List<AssistVO> listAssistsByRecord(String modelName, Long recordId) {
    return target.listAssistsByRecord(modelName, recordId);
  }

  @Override
  public AssistRequestEntity requirePendingAssistSource(
      Long assistId, String expectedModelName, Long userId) {
    return target.requirePendingAssistSource(assistId, expectedModelName, userId);
  }
}
