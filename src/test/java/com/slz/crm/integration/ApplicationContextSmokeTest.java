package com.slz.crm.integration;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** 集成冒烟：在 H2(test profile) 上加载完整 Spring 上下文，使用内存存储/向量库与占位 key 离线验证全 Bean 图装配无冲突。 */
@SpringBootTest(
    properties = {
      "rag.vector-store.provider=in-memory",
      "knowledge.storage.provider=in-memory",
      "crm.ai.knowledge-retrieval.mock-enabled=false",
      "spring.ai.dashscope.api-key=sk-integration-smoke-placeholder",
      // Flyway 脚本是 MySQL 专有 DDL（V1 含 generated always as(if(...))stored），H2 无法解析；
      // 本冒烟只验 bean 图装配，故关 Flyway，schema 交 auto-table（contextLoads 不查表）。
      // 注：真 MySQL 上的 Flyway 全量迁移由 Docker 的 AbstractMySqlIT 系列验证。
      "spring.flyway.enabled=false"
    })
@ActiveProfiles("test")
class ApplicationContextSmokeTest {

  /** 上下文能加载即通过：任何 bean 冲突/缺失依赖/装配错误都会在此暴露为加载失败。 */
  @Test
  void contextLoads() {
    // 断言由 @SpringBootTest 上下文加载本身完成；无需额外语句。
  }
}
