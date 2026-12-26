package com.slz.crm.platform.contract;

import java.util.List;
import java.util.Map;
import org.springframework.ai.tool.ToolCallback;

/**
 * 中立模型调用选项：统一向各 provider 实现传递思考模式、采样参数与工具回调，避免调用方依赖专有 options。
 *
 * @param model 覆盖默认模型名（null = 用配置默认）
 * @param thinking 是否开启思维链（DashScope 兼容模式映射为 enable_thinking）
 * @param temperature 采样温度（null = 用模型默认）
 * @param maxTokens 最大输出 token 数（null = 不限制）
 * @param toolCallbacks 工具回调列表（null/空 = 无工具）
 * @param toolContext 工具执行上下文（null = 无）
 * @param extra 透传到 provider 的额外键值对
 */
public record ModelCallOptions(
    String model,
    boolean thinking,
    Double temperature,
    Integer maxTokens,
    List<ToolCallback> toolCallbacks,
    Map<String, Object> toolContext,
    Map<String, Object> extra) {

  /** 无额外参数的默认选项（走配置默认值）。 */
  public static ModelCallOptions defaults() {
    return new ModelCallOptions(null, false, null, null, null, null, Map.of());
  }

  /**
   * 便捷工厂：带工具回调的选项（其他字段用默认）。
   *
   * @param callbacks 工具回调列表
   * @param context 工具执行上下文（可 null）
   * @return 带 tools 的 ModelCallOptions
   */
  public static ModelCallOptions withTools(
      List<ToolCallback> callbacks, Map<String, Object> context) {
    return new ModelCallOptions(null, false, null, null, callbacks, context, Map.of());
  }

  /**
   * @return 是否有工具回调（非 null 且非空）
   */
  public boolean hasTools() {
    return toolCallbacks != null && !toolCallbacks.isEmpty();
  }
}
