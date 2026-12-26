package com.slz.crm.platform.contract;

/**
 * 助手 SSE 统一事件名与 payload 契约：事件顺序冻结为 {@code start → meta → sources? → thinking* → delta* →
 * references? → title? → done | cancelled | stopped | error}。
 *
 * <p>除 {@link #PING} 外，业务事件须携带单调递增 {@code id:}（{@code <generationId>:<seq>}）用于断线只重放缓冲，绝不重跑模型。
 */
public enum SseEventName {

  /**
   * 流开始。payload 字段冻结：{@code sessionId}、{@code assistantMessageId}、{@code generationId}。 {@code
   * generationId} 是断线续传与事件 {@code id:} 的根，客户端须保存。
   */
  START("start"),

  /**
   * 会话/模型/开关元信息。payload 字段冻结：{@code provider}、{@code model}、 {@code useKnowledgeBase}、{@code
   * thinking}。
   */
  META("meta"),

  /**
   * 检索到的知识库片段（答案生成前先发）。payload = {@code [SourceReference]}， 必须用冻结的 {@link SourceReference}（含 {@code
   * chunkIndex/pageNo/chunkId}）。
   */
  SOURCES("sources"),

  /** 思考过程增量。payload 字段冻结：{@code text}、{@code finished}；仅在 {@code thinking=true} 时出现。 */
  THINKING("thinking"),

  /** 答案正文增量。payload 字段冻结：{@code content}。前端按序拼接即为完整回答。 */
  DELTA("delta"),

  /** 实际被引用的来源与业务实体。payload 字段冻结：{@code citations:[n]}、{@code items:[{type,id,name}]}。 */
  REFERENCES("references"),

  /** 异步会话标题，payload 字段冻结为 {@code text}；可能在 {@code done} 之后补发，不作为流结束信号。 */
  TITLE("title"),

  /**
   * 正常结束。payload 字段冻结：{@code sessionId}、{@code cancelled:false}、 {@code
   * usage:{input,output,total}}。usage 用于 token 计量核对，不得省略。
   */
  DONE("done"),

  /** 客户端主动取消。payload 字段冻结：{@code reason}。 */
  CANCELLED("cancelled"),

  /** 被同会话新请求接管（旧流让位）。payload 字段冻结：{@code reason}。 */
  STOPPED("stopped"),

  /**
   * 服务端异常。payload 字段冻结：{@code code}、{@code msg}、可选 {@code retryAfterSeconds}。 脱敏：不透堆栈/SQL；断线续传失效时
   * {@code code} 用 {@link PlatformErrorCode#RESUME_UNAVAILABLE}。
   */
  ERROR("error"),

  /** 心跳注释帧（SSE comment {@code :ping}）。<b>无 id、不缓冲、不重放</b>，前端忽略 payload。 */
  PING("ping");

  private final String wireName;

  SseEventName(String wireName) {
    this.wireName = wireName;
  }

  /**
   * @return 写到 SSE {@code event:} 后的名字（小写，前端以此分发）
   */
  public String wireName() {
    return wireName;
  }
}
