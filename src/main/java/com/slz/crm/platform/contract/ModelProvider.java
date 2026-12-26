package com.slz.crm.platform.contract;

import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.embedding.EmbeddingRequest;
import reactor.core.publisher.Flux;

/**
 * AI 模型层统一出口：屏蔽 dashscope / openai-compatible / vllm 差异，实现须无状态且线程安全。
 *
 * <p>所有非流式调用通过 {@link ModelCallResult} 强制携带 usage；流式调用需在 {@code done} 事件前向 {@link
 * TokenUsageRecorder} 上报 usage。
 */
public interface ModelProvider {

  /**
   * @return Provider 标识：{@code dashscope}（默认）| {@code openai-compatible} | {@code vllm}
   */
  String provider();

  /**
   * 同步对话调用（带 usage 计量）。
   *
   * @param prompt 完整 Prompt（含系统提示词/历史/工具定义）
   * @return 模型输出文本 + usage；调用失败抛业务异常而非返回 null
   */
  ModelCallResult<String> chat(Prompt prompt);

  /**
   * 带调用选项的同步对话调用（由调用方显式传入 thinking/temperature/maxTokens）。
   *
   * @param prompt 完整 Prompt
   * @param options 中立调用选项（null 等效 {@link #chat(Prompt)}）
   * @return 模型输出文本 + usage
   */
  default ModelCallResult<String> chat(Prompt prompt, ModelCallOptions options) {
    return chat(prompt);
  }

  /**
   * 流式对话调用（SSE 用）。
   *
   * <p>调用方负责在流结束时把 usage 上报 {@link TokenUsageRecorder}，并遵守 SSE 事件契约 （{@code delta} 增量 / {@code
   * done} 终态）。
   *
   * @param prompt 完整 Prompt
   * @return Spring AI 流式响应；取消订阅即取消生成（不得吞 {@code onError}）
   */
  Flux<ChatResponse> streamChat(Prompt prompt);

  /**
   * 带调用选项的流式对话调用（thinking 会映射至兼容模式的 enable_thinking）。
   *
   * @param prompt 完整 Prompt
   * @param options 中立调用选项（null 等效 {@link #streamChat(Prompt)}）
   * @return Spring AI 流式响应
   */
  default Flux<ChatResponse> streamChat(Prompt prompt, ModelCallOptions options) {
    return streamChat(prompt);
  }

  /**
   * 文本向量（知识库入库/检索共用）。
   *
   * @param request 向量请求（模型/维度由实现按配置注入）
   * @return 向量值 + usage；调用失败抛业务异常
   */
  ModelCallResult<float[]> embed(EmbeddingRequest request);

  /**
   * 图片视觉向量：直接将图片像素编码进独立视觉向量空间，不与文本向量空间混用。
   *
   * <p>视觉 embedding 为可选能力，未实现时抛 {@link UnsupportedOperationException}，调用方应按降级处理。
   *
   * @param imageBytes 图片原始字节（PNG/JPEG/WebP 等，实现按 mime 声明转 data URI）
   * @param mimeType 图片 MIME（如 {@code image/png}）；空则实现按 {@code image/png} 兜底
   * @return 视觉向量 + usage；调用失败抛业务异常（不返回 null）
   */
  default ModelCallResult<float[]> embedImage(byte[] imageBytes, String mimeType) {
    throw new UnsupportedOperationException(
        "Provider " + provider() + " 未实现视觉 embedding（embedImage）");
  }

  /**
   * 视觉/OCR 多模态调用（理解文本始终注入，图片向量仅按需懒生成）。
   *
   * @param prompt 多模态 Prompt（含 image media）
   * @return 模型输出文本 + usage
   */
  ModelCallResult<String> vision(Prompt prompt);

  /**
   * 带调用选项的视觉/OCR 多模态调用。
   *
   * @param prompt 多模态 Prompt
   * @param options 中立调用选项（null 等效 {@link #vision(Prompt)}）
   * @return 模型输出文本 + usage
   */
  default ModelCallResult<String> vision(Prompt prompt, ModelCallOptions options) {
    return vision(prompt);
  }
}
