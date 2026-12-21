package com.slz.crm.server.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.slz.crm.pojo.entity.SalesLeadEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 销售线索 Mapper（add-lead-management-and-conversion-funnel 任务 1.3）。
 *
 * <p>基础 CRUD 由 MyBatis-Plus BaseMapper 提供；线索按状态/负责人/模糊查询走 ServiceImpl 的 LambdaQueryWrapper，无需额外
 * XML。
 */
@Mapper
public interface SalesLeadMapper extends BaseMapper<SalesLeadEntity> {
  /** 并发转化和其他写操作在同一线索行上串行执行。 */
  @Select("SELECT * FROM sales_lead WHERE id = #{id} FOR UPDATE")
  SalesLeadEntity selectByIdForUpdate(@Param("id") Long id);
}
