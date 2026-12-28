package com.slz.crm.server.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.util.Map;
import java.util.TreeMap;

/** 工具参数与草稿载荷规范化 JSON 支持：保证键序与等价空白输入生成稳定签名。 */
final class CanonicalJsonSupport {

  private static final ObjectMapper CANONICAL_MAPPER =
      new ObjectMapper().configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);

  private CanonicalJsonSupport() {}

  /** 将 JSON 字符串规范化为有序紧凑 JSON；空输入统一视作 {@code {}}，非法 JSON 按去首尾空白返回。 */
  static String canonicalize(String rawJson) {
    String result;
    if (rawJson == null || rawJson.isBlank()) {
      result = "{}";
    } else {
      String trimmed = rawJson.trim();
      try {
        JsonNode node = CANONICAL_MAPPER.readTree(trimmed);
        Object normalized = CANONICAL_MAPPER.treeToValue(node, Object.class);
        result = CANONICAL_MAPPER.writeValueAsString(sortMaps(normalized));
      } catch (JsonProcessingException ignored) {
        result = trimmed;
      }
    }
    return result;
  }

  /** 将参数 Map 规范化为有序紧凑 JSON，可选剔除指定键（如草稿重试对比时排除 pendingId）。 */
  static String canonicalizeMap(Map<String, Object> args, String... excludedKeys) {
    Map<String, Object> copy = new TreeMap<>();
    if (args != null) {
      copy.putAll(args);
    }
    if (excludedKeys != null) {
      for (String key : excludedKeys) {
        copy.remove(key);
      }
    }
    String result;
    try {
      result = CANONICAL_MAPPER.writeValueAsString(sortMaps(copy));
    } catch (JsonProcessingException ignored) {
      result = String.valueOf(copy);
    }
    return result;
  }

  private static Object sortMaps(Object value) {
    Object result = value;
    if (value instanceof Map<?, ?> map) {
      Map<String, Object> sorted = new TreeMap<>();
      for (Map.Entry<?, ?> entry : map.entrySet()) {
        sorted.put(String.valueOf(entry.getKey()), sortMaps(entry.getValue()));
      }
      result = sorted;
    } else if (value instanceof java.util.List<?> list) {
      result = list.stream().map(CanonicalJsonSupport::sortMaps).toList();
    }
    return result;
  }
}
