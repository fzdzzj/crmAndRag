package com.slz.crm.server.schedule;

import com.slz.crm.pojo.entity.CustomerCompanyEntity;
import com.slz.crm.pojo.entity.CustomerPoolLogEntity;
import com.slz.crm.server.constant.CustomerPoolConstant;
import com.slz.crm.server.mapper.CustomerCompanyMapper;
import com.slz.crm.server.mapper.CustomerPoolLogMapper;
import java.time.LocalDateTime;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 客户公海池超时自动回收调度：每日凌晨 2 点扫描超时未跟进私海客户并释放回公海（手动触发端点复用 113 权限）。
 *
 * <p>单副本假设：无锁单机调度（Spring @Scheduled，无分布式锁），多副本部署会并发触发重复回收扫描。
 */
@Slf4j
@Component
public class CustomerPoolRecycleScheduler {

  @Autowired private CustomerCompanyMapper customerCompanyMapper;

  @Autowired private CustomerPoolLogMapper customerPoolLogMapper;

  /** cron：每天凌晨 02:00（服务器时区）执行一次超时自动回收。 */
  @Scheduled(cron = "0 0 2 * * ?")
  public void scheduledRecycle() {
    int recycled = recycleOverdueCustomers();
    if (recycled > 0) {
      log.info("客户公海池超时自动回收完成，共回收私海客户 {} 家", recycled);
    }
  }

  /**
   * 扫描并回收超时未跟进的私海客户，返回本次回收数量。
   *
   * @return 回收的客户公司数量
   */
  public int recycleOverdueCustomers() {
    List<CustomerCompanyEntity> overdue = customerCompanyMapper.selectRecyclableCustomers();
    int recycled = 0;
    for (CustomerCompanyEntity company : overdue) {
      Long previousOwner = company.getOwnerId();
      CustomerCompanyEntity update = new CustomerCompanyEntity();
      update.setId(company.getId());
      update.setPoolStatus(CustomerPoolConstant.POOL_STATUS_PUBLIC);
      update.setOwnerId(null);
      update.setPoolReleaseTime(LocalDateTime.now());
      update.setPoolReleaseReason(CustomerPoolConstant.REASON_AUTO_RECYCLE);
      customerCompanyMapper.updateById(update);

      CustomerPoolLogEntity logEntity = new CustomerPoolLogEntity();
      logEntity.setCompanyId(company.getId());
      logEntity.setOperatorId(CustomerPoolConstant.SYSTEM_OPERATOR_ID);
      logEntity.setActionType(CustomerPoolConstant.ACTION_AUTO_RECYCLE);
      logEntity.setPreviousOwnerId(previousOwner);
      logEntity.setNewOwnerId(null);
      logEntity.setReason(CustomerPoolConstant.REASON_AUTO_RECYCLE);
      customerPoolLogMapper.insert(logEntity);
      recycled++;
    }
    return recycled;
  }
}
