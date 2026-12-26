package com.slz.crm.knowledge.document;

import com.slz.crm.platform.contract.CrmVectorStore;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 图片视觉向量清除钩子：供文档物理删除链在无需方法入参透传的情况下定位已装配的图片向量库；未绑定时无操作，单个清理失败只记 WARN 不阻断双清。 */
public final class ImageVectorCleanupRegistry {

  private static final Logger LOG = LoggerFactory.getLogger(ImageVectorCleanupRegistry.class);

  private static final AtomicReference<CrmVectorStore> IMAGE_STORE = new AtomicReference<>();

  private ImageVectorCleanupRegistry() {}

  /**
   * 绑定已装配的图片向量库（幂等；重复绑定以后者为准，便于测试替换）。
   *
   * @param imageVectorStore 图片视觉向量库（null = 解绑）
   */
  public static void bind(CrmVectorStore imageVectorStore) {
    IMAGE_STORE.set(imageVectorStore);
  }

  /** 解绑（测试清理用；生产在进程生命周期内只绑定一次）。 */
  public static void unbind() {
    IMAGE_STORE.set(null);
  }

  /**
   * @return 当前是否已装配图片向量库。
   */
  public static boolean assembled() {
    return IMAGE_STORE.get() != null;
  }

  /**
   * @return 已装配的图片向量库（未装配 = null；写路径 {@code ImageVectorFlushSupport} 用）。
   */
  static CrmVectorStore store() {
    return IMAGE_STORE.get();
  }

  /**
   * 清某文档在 image 集合的全部视觉向量（按 documentId，与文本集合同一清理口径）。
   *
   * @param documentId 文档业务键（空 = 零调用）
   * @return 是否真的发生了清理调用（未装配 = false）
   */
  @SuppressWarnings("PMD.AvoidCatchingGenericException") // 外部库删除多源：失败只告警，不挡文本侧权威清理
  public static boolean deleteByDocumentId(String documentId) {
    CrmVectorStore store = IMAGE_STORE.get();
    boolean invoked = store != null && documentId != null && !documentId.isBlank();
    if (invoked) {
      try {
        store.deleteByDocumentId(documentId);
      } catch (Exception exception) {
        LOG.warn("图片视觉向量清理失败（文本侧双清继续）: documentId={}", documentId, exception);
        invoked = false;
      }
    }
    return invoked;
  }
}
