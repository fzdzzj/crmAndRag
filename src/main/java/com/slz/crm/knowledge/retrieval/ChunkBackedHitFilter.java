package com.slz.crm.knowledge.retrieval;

import com.slz.crm.platform.contract.VectorSearchHit;
import com.slz.crm.server.mapper.DocumentVectorChunkMapper;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 向量命中二次校验：仅保留切片与所属文档仍有效（未软删）的命中。
 *
 * <p>防御两类残留：向量删除失败的索引点位、同文档并发摄取/重建在删除之后重新 upsert 的点位；mapper 未装配（兼容构造）时保持旧行为。
 */
final class ChunkBackedHitFilter {

  private ChunkBackedHitFilter() {}

  static List<VectorSearchHit> filter(
      List<VectorSearchHit> hits, DocumentVectorChunkMapper chunkMapper) {
    List<VectorSearchHit> result = hits;
    if (chunkMapper != null && hits != null && !hits.isEmpty()) {
      Set<Long> candidateIds = new HashSet<>();
      for (VectorSearchHit hit : hits) {
        Long chunkId = parseChunkId(hit.chunkId());
        if (chunkId != null) {
          candidateIds.add(chunkId);
        }
      }
      Set<Long> activeIds =
          candidateIds.isEmpty()
              ? Set.of()
              : new HashSet<>(chunkMapper.selectActiveChunkIds(new ArrayList<>(candidateIds)));
      result =
          hits.stream()
              .filter(
                  hit -> {
                    Long chunkId = parseChunkId(hit.chunkId());
                    return chunkId != null && activeIds.contains(chunkId);
                  })
              .toList();
    }
    return result;
  }

  private static Long parseChunkId(String chunkId) {
    Long result = null;
    if (chunkId != null && !chunkId.isBlank()) {
      try {
        result = Long.valueOf(chunkId.strip());
      } catch (NumberFormatException invalidChunkId) {
        result = null;
      }
    }
    return result;
  }
}
