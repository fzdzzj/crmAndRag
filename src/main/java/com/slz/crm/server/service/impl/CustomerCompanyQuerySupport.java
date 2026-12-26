package com.slz.crm.server.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.slz.crm.common.enumeration.ErrorCode;
import com.slz.crm.common.exiception.BaseException;
import com.slz.crm.common.untils.AOTOExcelUntil;
import com.slz.crm.pojo.dto.CustomerCompanyDTO;
import com.slz.crm.pojo.entity.CustomerCompanyEntity;
import com.slz.crm.pojo.excel.GetCustomerCompanyExcel;
import java.util.List;

/** 客户公司查询条件装配与模板导出支持类（无状态静态工具）。 */
final class CustomerCompanyQuerySupport {

  private CustomerCompanyQuerySupport() {}

  /**
   * 组合查询条件装配：九字段非空白过滤与软删位过滤。
   *
   * @param dto 查询条件
   * @return 组装好的查询 wrapper
   */
  static LambdaQueryWrapper<CustomerCompanyEntity> customQueryWrapper(CustomerCompanyDTO dto) {
    LambdaQueryWrapper<CustomerCompanyEntity> wrapper = new LambdaQueryWrapper<>();
    CustomerCompanySupport.likeIfNotBlank(
        wrapper, CustomerCompanyEntity::getCompanyName, dto.getCompanyName());
    CustomerCompanySupport.likeIfNotBlank(
        wrapper, CustomerCompanyEntity::getIndustry, dto.getIndustry());
    CustomerCompanySupport.eqIfNotBlank(
        wrapper, CustomerCompanyEntity::getCustomerType, dto.getCustomerType());
    CustomerCompanySupport.likeIfNotBlank(
        wrapper, CustomerCompanyEntity::getBelongGroup, dto.getBelongGroup());
    CustomerCompanySupport.likeIfNotBlank(wrapper, CustomerCompanyEntity::getDept, dto.getDept());
    CustomerCompanySupport.likeIfNotBlank(
        wrapper, CustomerCompanyEntity::getAddress, dto.getAddress());
    CustomerCompanySupport.likeIfNotBlank(wrapper, CustomerCompanyEntity::getPhone, dto.getPhone());
    CustomerCompanySupport.likeIfNotBlank(
        wrapper, CustomerCompanyEntity::getWebsite, dto.getWebsite());
    CustomerCompanySupport.likeIfNotBlank(
        wrapper, CustomerCompanyEntity::getDescription, dto.getDescription());
    if (dto.getIsDeleted() != null) {
      wrapper.eq(CustomerCompanyEntity::getIsDeleted, dto.getIsDeleted());
    }
    return wrapper;
  }

  /**
   * 分组查询前置：校验分组字段合法性并过滤未删除记录。
   *
   * @param field 分组字段（industry/customerType/ownerId）
   * @return 组装好的查询 wrapper
   */
  static LambdaQueryWrapper<CustomerCompanyEntity> groupFieldQuery(String field) {
    if (!List.of("industry", "customerType", "ownerId").contains(field)) {
      throw new BaseException(ErrorCode.PARAM_FORMAT_ERROR);
    }
    return new LambdaQueryWrapper<CustomerCompanyEntity>()
        .eq(CustomerCompanyEntity::getIsDeleted, false);
  }

  /**
   * 集团维度模糊查询 wrapper。
   *
   * @param belongGroup 所属集团（like 匹配）
   * @return 组装好的查询 wrapper
   */
  static LambdaQueryWrapper<CustomerCompanyEntity> belongGroupQuery(String belongGroup) {
    return new LambdaQueryWrapper<CustomerCompanyEntity>()
        .like(CustomerCompanyEntity::getBelongGroup, belongGroup)
        .eq(CustomerCompanyEntity::getIsDeleted, false);
  }

  /**
   * 生成导入模板字节流。
   *
   * @param aotoExcelUntil Excel 导出工具
   * @return 模板字节流
   */
  static byte[] buildTemplateBytes(AOTOExcelUntil aotoExcelUntil) {
    List<GetCustomerCompanyExcel> rows = List.of(new GetCustomerCompanyExcel());
    return aotoExcelUntil.AOTOExcelByStream(rows, "customer_company_template.xlsx");
  }
}
