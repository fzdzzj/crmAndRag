package com.slz.crm.platform.contract;

/** 向量库健康探测契约：将运维健康探测与向量读写契约解耦；Qdrant 走原生 gRPC 6334 探测且实现须支持并发调用。 */
public interface CrmVectorStoreHealth {

  /**
   * @return 组件名，用于 health 指示器命名（如 {@code vectorStoreQdrant} / {@code vectorStoreInMemory}）
   */
  String componentName();

  /**
   * @return true 表示当前运行在内存回退实现（生产应为 false，否则健康检查降级为 WARN）
   */
  boolean inMemoryFallback();

  /**
   * @return 当前使用的集合名（与配置 {@code knowledge.qdrant.collection} 或内存实现占位名一致）
   */
  String collectionName();

  /**
   * @return true 表示当前可用（Qdrant 可连通且集合存在；内存实现恒 true）
   */
  boolean probe();
}
