package com.slz.crm.knowledge.vector;

import com.slz.crm.platform.contract.VectorRecord;
import io.qdrant.client.ConditionFactory;
import io.qdrant.client.PointIdFactory;
import io.qdrant.client.ValueFactory;
import io.qdrant.client.VectorsFactory;
import io.qdrant.client.grpc.JsonWithInt.Value;
import io.qdrant.client.grpc.Points.Condition;
import io.qdrant.client.grpc.Points.Filter;
import io.qdrant.client.grpc.Points.PointId;
import io.qdrant.client.grpc.Points.PointStruct;
import io.qdrant.client.grpc.Points.RetrievedPoint;
import io.qdrant.client.grpc.Points.ScrollPoints;
import io.qdrant.client.grpc.Points.WithPayloadSelector;
import io.qdrant.client.grpc.Points.WithVectorsSelector;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Qdrant gRPC protobuf 的强类型装配支持类（已彻底移除反射，依赖 compile 作用域 protobuf-java 与 io.qdrant:client:1.13.0 强类型
 * API）。纯静态、无状态：PointStruct/Filter 构建（含 MatchAny 批量过滤）与 payload 解析均在编译期受类型检查。
 */
final class QdrantReflectionSupport {

  private QdrantReflectionSupport() {}

  /** metadata 统一遵循 String 类目/ID、Long 0/1 布尔约定。 */
  static PointStruct toPoint(VectorRecord record) {
    Map<String, Value> payload = new HashMap<>();
    record.metadata().forEach((key, value) -> payload.put(key, valueOf(value)));
    payload.put("documentId", valueOf(record.documentId()));
    payload.put("chunkId", valueOf(record.chunkId()));
    payload.put(
        "chunkIndex", valueOf(record.chunkIndex() == null ? 0L : record.chunkIndex().longValue()));
    payload.put("text", valueOf(record.text()));
    return PointStruct.newBuilder()
        .setId(PointIdFactory.id(UUID.fromString(record.id())))
        .setVectors(VectorsFactory.vectors(record.embedding()))
        .putAllPayload(payload)
        .build();
  }

  static Value valueOf(Object value) {
    Value result;
    if (value instanceof String stringValue) {
      result = ValueFactory.value(stringValue);
    } else if (value instanceof Boolean boolValue) {
      result = ValueFactory.value(boolValue ? 1L : 0L);
    } else if (value instanceof Double doubleValue) {
      result = ValueFactory.value(doubleValue);
    } else if (value instanceof Number numberValue) {
      result = ValueFactory.value(numberValue.longValue());
    } else {
      result = ValueFactory.value(String.valueOf(value));
    }
    return result;
  }

  static Filter toFilter(Map<String, Object> filter) {
    Filter.Builder builder = Filter.newBuilder();
    if (filter != null) {
      filter.forEach((key, value) -> builder.addMust(toCondition(key, value)));
    }
    return builder.build();
  }

  static Filter documentFilter(String documentId) {
    return Filter.newBuilder()
        .addMust(ConditionFactory.matchKeyword("documentId", documentId))
        .build();
  }

  private static Condition toCondition(String key, Object value) {
    Condition result;
    if (value instanceof Collection<?> values) {
      result = toMatchAnyCondition(key, values);
    } else if (value instanceof String stringValue) {
      result = ConditionFactory.matchKeyword(key, stringValue);
    } else if (value instanceof Boolean boolValue) {
      result = ConditionFactory.match(key, boolValue ? 1L : 0L);
    } else if (value instanceof Number numberValue) {
      result = ConditionFactory.match(key, numberValue.longValue());
    } else {
      result = ConditionFactory.matchKeyword(key, String.valueOf(value));
    }
    return result;
  }

  private static Condition toMatchAnyCondition(String key, Collection<?> values) {
    List<String> keywords = new ArrayList<>(values.size());
    for (Object item : values) {
      if (item != null) {
        keywords.add(String.valueOf(item));
      }
    }
    Condition result;
    if (keywords.isEmpty()) {
      result = ConditionFactory.matchKeyword(key, "");
    } else {
      result = ConditionFactory.matchKeywords(key, keywords);
    }
    return result;
  }

  static Map<String, Object> toMetadata(Map<?, ?> payload) {
    Map<String, Object> metadata = new HashMap<>();
    payload.forEach(
        (key, rawValue) -> {
          String name = String.valueOf(key);
          if (rawValue instanceof Value value) {
            if (value.hasStringValue()) {
              metadata.put(name, value.getStringValue());
            } else if (value.hasIntegerValue()) {
              metadata.put(name, value.getIntegerValue());
            } else if (value.hasDoubleValue()) {
              metadata.put(name, value.getDoubleValue());
            } else if (value.hasBoolValue()) {
              metadata.put(name, value.getBoolValue() ? 1L : 0L);
            } else {
              metadata.put(name, String.valueOf(value));
            }
          } else {
            metadata.put(name, String.valueOf(rawValue));
          }
        });
    return metadata;
  }

  static List<Float> toFloatList(float[] values) {
    List<Float> result = new ArrayList<>(values.length);
    for (float value : values) {
      result.add(value);
    }
    return result;
  }

  static ScrollPoints buildScrollRequest(String collection, int pageSize, PointId offset) {
    ScrollPoints.Builder builder =
        ScrollPoints.newBuilder()
            .setCollectionName(collection)
            .setLimit(pageSize)
            .setWithPayload(WithPayloadSelector.newBuilder().setEnable(true).build())
            .setWithVectors(WithVectorsSelector.newBuilder().setEnable(false).build());
    if (offset != null) {
      builder.setOffset(offset);
    }
    return builder.build();
  }

  static void collectDocumentIds(List<RetrievedPoint> points, Value emptyValue, Set<String> sink) {
    for (RetrievedPoint point : points) {
      String documentId = point.getPayloadOrDefault("documentId", emptyValue).getStringValue();
      if (documentId != null && !documentId.isBlank()) {
        sink.add(documentId);
      }
    }
  }
}
