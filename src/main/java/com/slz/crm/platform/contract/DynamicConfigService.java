package com.slz.crm.platform.contract;

/** 运行期动态配置读取契约：仅承载可调策略参数（密钥仍走环境变量），实现需支持并发读与有界刷新。 */
public interface DynamicConfigService {

  /**
   * 读取配置值；未配置时返回默认值（不抛异常）。
   *
   * @param key 配置键（命名空间用点分，如 {@code rag.retrieval.topK}）
   * @param type 期望类型（String/Integer/Long/Boolean/Double/List&lt;String&gt;）
   * @param defaultValue 未配置或类型不匹配时返回的默认值
   * @param <T> 值类型
   * @return 当前生效值
   */
  <T> T get(String key, Class<T> type, T defaultValue);
}
