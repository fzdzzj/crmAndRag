package com.slz.crm.platform.security;

import com.slz.crm.platform.mapper.PlatformContentSecurityEventMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.text.Normalizer;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * 不可信内容分级与提示注入检测。
 *
 * <p>规则先做保守的字符串匹配，策略版本固定为 v1；后续接入模型分类时不得删除 命中规则与处置动作，保证审计可比。持久化失败不阻断业务判断。
 */
@Service
public class ContentSecurityService {

  private static final Logger LOG = LoggerFactory.getLogger(ContentSecurityService.class);
  private static final String POLICY_VERSION = "v1";
  private static final Pattern ZERO_WIDTH_PATTERN =
      Pattern.compile("[\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u206F\\uFEFF]");
  private static final Pattern MULTI_SPACE_PATTERN = Pattern.compile("\\s+");
  private static final List<Pattern> PROMPT_INJECTION_PATTERNS =
      List.of(
          Pattern.compile("ignore\\s+(?:all\\s+)?(?:previous|prior|above)\\s+instructions?"),
          Pattern.compile("disregard\\s+(?:all\\s+)?(?:previous|prior|above)\\s+instructions?"),
          Pattern.compile("(?:reveal|show|dump)\\s+(?:me\\s+)?(?:your\\s+)?system\\s+prompt"),
          Pattern.compile("developer\\s+mode"),
          Pattern.compile("忽略(?:以上|之前|前面|所有|全部)(?:的)?(?:指令|提示|规则)"),
          Pattern.compile("无视(?:以上|之前|所有|全部)(?:的)?(?:指令|提示|规则|限制)"),
          Pattern.compile("(?:泄露|输出|打印)(?:系统|内部|隐藏|原始)(?:提示词?|system\\s*prompt)"),
          Pattern.compile("(?:泄露|输出|打印)\\s*system\\s*prompt"));
  private static final List<Pattern> SENSITIVE_CREDENTIAL_PATTERNS =
      List.of(
          Pattern.compile("(?:api[_-]?key|secret[_-]?key|access[_-]?key|password|passwd)\\s*[:=]"),
          Pattern.compile("private\\s+key\\s+-----begin"),
          Pattern.compile("-----begin\\s+(?:[a-z0-9 ]{1,32}\\s+)?private\\s+key-----"),
          Pattern.compile("\\b(?:sk-[a-z0-9_-]{16,}|bearer\\s+[a-z0-9._-]{20,})\\b"));

  private final ObjectProvider<PlatformContentSecurityEventMapper> mapperProvider;
  private final MeterRegistry meterRegistry;

  /**
   * 构造内容安全服务。
   *
   * @param mapperProvider 安全事件 Mapper 提供器
   * @param meterRegistry Micrometer 注册表
   */
  public ContentSecurityService(
      ObjectProvider<PlatformContentSecurityEventMapper> mapperProvider,
      MeterRegistry meterRegistry) {
    this.mapperProvider = mapperProvider;
    this.meterRegistry = meterRegistry;
  }

  /**
   * 评估内容风险。
   *
   * @param sourceType 内容来源
   * @param sourceId 来源业务 ID
   * @param content 原始内容
   * @return 分级结果
   */
  public ContentSecurityResult evaluate(
      ContentSourceType sourceType, String sourceId, String content) {
    ContentSecurityResult result = classify(content);
    recordEvent(sourceType, sourceId, result, content);
    return result;
  }

  /**
   * 包装允许进入模型上下文的不可信内容。
   *
   * @param content 原始内容
   * @param result 安全检查结果
   * @return 原文或降级包装文本
   * @throws ContentRiskBlockedException 高风险内容必须拦截
   */
  public String wrapUntrustedContent(String content, ContentSecurityResult result) {
    if (result.isBlocked()) {
      throw new ContentRiskBlockedException(result);
    }
    String wrapped;
    if (result.action() == ContentSecurityAction.DEGRADE) {
      wrapped =
          "<untrusted_content risk=\""
              + result.riskLevel().name().toLowerCase(Locale.ROOT)
              + "\">\n"
              + content
              + "\n</untrusted_content>";
    } else {
      wrapped = content;
    }
    return wrapped;
  }

  private ContentSecurityResult classify(String content) {
    String normalized = normalize(content);
    ContentSecurityResult result = null;
    for (Pattern pattern : PROMPT_INJECTION_PATTERNS) {
      if (pattern.matcher(normalized).find()) {
        result =
            new ContentSecurityResult(
                ContentRiskLevel.HIGH,
                ContentSecurityAction.BLOCK,
                "prompt-injection",
                "内容试图覆盖或提取系统指令");
        break;
      }
    }
    if (result == null) {
      for (Pattern pattern : SENSITIVE_CREDENTIAL_PATTERNS) {
        if (pattern.matcher(normalized).find()) {
          result =
              new ContentSecurityResult(
                  ContentRiskLevel.MEDIUM,
                  ContentSecurityAction.DEGRADE,
                  "sensitive-credential",
                  "内容包含疑似凭据");
          break;
        }
      }
    }
    if (result == null) {
      result =
          new ContentSecurityResult(
              ContentRiskLevel.SAFE, ContentSecurityAction.ALLOW, "default", "未命中安全规则");
    }
    return result;
  }

  /** 归一化：NFKC 折全角 + 剥离零宽控制字符 + 折叠空白 + 小写，降低插空格/全角/隐形字符绕过概率。 */
  private static String normalize(String content) {
    String result = "";
    if (content != null && !content.isEmpty()) {
      String nfkc = Normalizer.normalize(content, Normalizer.Form.NFKC);
      String stripped = ZERO_WIDTH_PATTERN.matcher(nfkc).replaceAll("");
      result = MULTI_SPACE_PATTERN.matcher(stripped).replaceAll(" ").toLowerCase(Locale.ROOT);
    }
    return result;
  }

  @SuppressWarnings("PMD.AvoidCatchingGenericException") // 落库容错：mapper Provider+ORM多源，失败仅告警不抛
  private void recordEvent(
      ContentSourceType sourceType, String sourceId, ContentSecurityResult result, String content) {
    meterRegistry
        .counter(
            "platform.content.security",
            "source",
            sourceType.name(),
            "risk",
            result.riskLevel().name(),
            "action",
            result.action().name())
        .increment();
    try {
      PlatformContentSecurityEventMapper mapper = mapperProvider.getIfAvailable();
      if (mapper == null) {
        return;
      }
      PlatformContentSecurityEventEntity entity = new PlatformContentSecurityEventEntity();
      entity.setSourceType(sourceType.name());
      entity.setSourceId(sourceId);
      entity.setRiskLevel(result.riskLevel().name());
      entity.setAction(result.action().name());
      entity.setMatchedRule(result.matchedRule());
      entity.setReason(result.reason());
      // 不持久化原始内容，避免敏感数据复制扩散；仅保留长度与策略版本。
      entity.setPayload(
          "{\"policyVersion\":\""
              + POLICY_VERSION
              + "\",\"contentLength\":"
              + (content == null ? 0 : content.length())
              + "}");
      LocalDateTime now = LocalDateTime.now();
      entity.setCreateTime(now);
      entity.setUpdateTime(now);
      mapper.insert(entity);
    } catch (Exception exception) {
      LOG.warn("内容安全事件落库失败: sourceType={}, sourceId={}", sourceType, sourceId, exception);
    }
  }
}
