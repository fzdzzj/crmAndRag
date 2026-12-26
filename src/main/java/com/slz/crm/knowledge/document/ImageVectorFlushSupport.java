package com.slz.crm.knowledge.document;

import com.slz.crm.knowledge.entity.DocumentVectorChunkEntity;
import com.slz.crm.knowledge.entity.UploadedFileEntity;
import com.slz.crm.platform.contract.CrmVectorStore;
import com.slz.crm.platform.contract.VectorRecord;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 视觉向量落库：待 chunk 落库取得 {@code documentId} 与 {@code chunkId} 后，回填暂存的视觉向量至独立 image 集合以对齐图文融合键；失败只记
 * WARN 不阻断文本入库。
 */
public final class ImageVectorFlushSupport {

  private static final Logger LOG = LoggerFactory.getLogger(ImageVectorFlushSupport.class);

  private ImageVectorFlushSupport() {}

  /**
   * 把本线程暂存的视觉向量写进 image 集合（无暂存/未装配 = 零调用，返回 0）。
   *
   * @param file 文档实体（取 documentId / 类目 / 文件名等 payload 口径）
   * @param children 已落库子块行（与 {@code chunks} 同序，chunk 写库后返回）
   * @param chunks 切片（与子块行同序；图片切片据 {@code extraMetadata} 判定）
   * @param imageVectorStore 图片视觉向量库（null = 未装配，零调用）
   * @return 实际写入的视觉向量条数
   */
  @SuppressWarnings("PMD.AvoidCatchingGenericException") // 视觉路写库多源失败：只丢视觉向量，不打断已完成的文本摄取
  public static int flush(
      UploadedFileEntity file,
      List<DocumentVectorChunkEntity> children,
      List<DocumentChunk> chunks,
      CrmVectorStore imageVectorStore) {
    Map<String, float[]> staged = ImageVisualVectorSupport.staged();
    int flushed = 0;
    if (imageVectorStore != null
        && file != null
        && children != null
        && chunks != null
        && !staged.isEmpty()) {
      try {
        List<VectorRecord> records = toImageRecords(file, children, chunks, staged);
        if (!records.isEmpty()) {
          imageVectorStore.upsertAll(records);
          flushed = records.size();
        }
      } catch (Exception exception) {
        LOG.warn("视觉向量写 image 集合失败（描述切片与文本检索不受影响）: documentId={}", file.getDocumentId(), exception);
      } finally {
        ImageVisualVectorSupport.end();
      }
    }
    return flushed;
  }

  /** 逐切片行配对视觉向量；只有图片描述切片（带资产 storageKey）才有对应视觉向量。 */
  private static List<VectorRecord> toImageRecords(
      UploadedFileEntity file,
      List<DocumentVectorChunkEntity> children,
      List<DocumentChunk> chunks,
      Map<String, float[]> staged) {
    List<VectorRecord> records = new ArrayList<>();
    int pairCount = Math.min(children.size(), chunks.size());
    for (int index = 0; index < pairCount; index++) {
      DocumentVectorChunkEntity entity = children.get(index);
      DocumentChunk chunk = chunks.get(index);
      if (entity != null
          && chunk != null
          && ImageSliceMetadata.isImageSlice(chunk.extraMetadata())) {
        float[] vector = staged.get(ImageSliceMetadata.storageKeyOf(chunk.extraMetadata()));
        if (vector != null && vector.length > 0) {
          records.add(DocumentIngestionSupport.createVectorRecord(file, entity, vector, chunk));
        }
      }
    }
    return records;
  }
}
