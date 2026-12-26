package com.slz.crm.platform.contract;

import java.util.List;

/**
 * 助手流式对话请求契约（{@code POST /ai/chat/stream}）。
 *
 * @param sessionId 会话 id，允许为 null（由后端生成并在 {@code start} 事件回传；同会话流请求按 sessionId 串行化）
 * @param message 用户输入，不能为空串
 * @param useKnowledgeBase 是否启用知识库检索（手动开关，不由 LLM 自动决定）
 * @param thinking 是否需要思考流
 * @param imageRef 聊天图片引用（显式指明且不回退历史图片），允许为 null
 * @param attachments 附件引用集合（业务文件 id / 知识库文档 id），允许为 null
 */
public record AssistantChatRequest(
    String sessionId,
    String message,
    Boolean useKnowledgeBase,
    Boolean thinking,
    String imageRef,
    List<String> attachments) {

  /**
   * 归一化构造：把 Boolean 统一成默认语义，避免上层到处判 null。
   *
   * @throws IllegalArgumentException message 为空时抛出
   */
  public AssistantChatRequest {
    if (message == null || message.isBlank()) {
      throw new IllegalArgumentException("message 不能为空");
    }
    useKnowledgeBase = useKnowledgeBase != null && useKnowledgeBase;
    thinking = thinking != null && thinking;
    if (attachments == null) {
      attachments = List.of();
    } else {
      attachments = List.copyOf(attachments);
    }
  }
}
