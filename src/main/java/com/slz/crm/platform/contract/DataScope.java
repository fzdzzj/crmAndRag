package com.slz.crm.platform.contract;

import com.slz.crm.common.enumeration.DataScopeLevel;
import java.util.List;

/** 数据范围解析契约：由 {@code DataScopeServiceImpl} 与 {@code QueryWrapperAspect} 落地，抽象为接口供助手等跨域模块解耦与单测替换。 */
public interface DataScope {

  /**
   * 解析用户的数据范围级别。
   *
   * @param user 当前用户上下文
   * @return 范围级别；NONE 表示该权限点不参与行级过滤
   */
  DataScopeLevel levelOf(UserContext user);

  /**
   * 解析可见部门集合（按 {@code sys_dept.parentId} 递归）。
   *
   * @param user 当前用户上下文
   * @return 可见部门 id 集合；ALL 时返回空集合（表示“无限制”，而非“无权限”）
   */
  List<Long> visibleDeptIds(UserContext user);

  /**
   * 判断某条业务数据是否可见（记录级判定，供助手/知识库复用）。
   *
   * @param user 当前用户上下文
   * @param ownerId 数据负责人用户 id
   * @param ownerDeptId 数据所属部门 id
   * @return true 表示可见；实现不得抛出越权异常，越权由调用方决定如何响应
   */
  boolean canRead(UserContext user, Long ownerId, Long ownerDeptId);
}
