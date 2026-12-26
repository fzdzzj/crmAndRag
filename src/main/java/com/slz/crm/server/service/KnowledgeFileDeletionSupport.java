package com.slz.crm.server.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.slz.crm.common.enumeration.ErrorCode;
import com.slz.crm.common.exiception.BaseException;
import com.slz.crm.knowledge.auth.KnowledgeBaseAuthorizationService;
import com.slz.crm.knowledge.document.ImageAssetCleanup;
import com.slz.crm.knowledge.entity.KnowledgeBaseEntity;
import com.slz.crm.knowledge.entity.UploadedFileEntity;
import com.slz.crm.knowledge.storage.FileStorageService;
import com.slz.crm.platform.contract.CrmVectorStore;
import com.slz.crm.platform.contract.UserContext;
import com.slz.crm.pojo.vo.KnowledgeFileVO;
import com.slz.crm.server.mapper.DocumentVectorChunkMapper;
import com.slz.crm.server.mapper.KnowledgeBaseMapper;
import com.slz.crm.server.mapper.UploadedFileMapper;

/**
 * 知识库文件详情/删除的授权与删除一致性协作类。
 *
 * <p>从 {@link KnowledgeAdminService} 拆出以控制既有类的 NCSS/圈复杂度；行为边界：
 *
 * <ul>
 *   <li>文件属于有效且未软删的知识库，且当前用户通过 {@code canRead}/{@code canWrite}；缺 900 由拦截器前置拒绝；
 *   <li>删除先按 documentId 显式持久化 {@code uploaded_file.is_deleted=1}，再按既有顺序清向量、图片资产/图片向量与切片行；
 *   <li>任一步清理失败向上抛出但已持久化标记不回滚，后续同一 DELETE 入口幂等复跑清理；重复 DELETE 对无残留的已删文件保持历史 false 响应。
 * </ul>
 */
final class KnowledgeFileDeletionSupport {

  private KnowledgeFileDeletionSupport() {}

  static KnowledgeFileVO readAuthorizedFile(
      String documentId,
      UserContext user,
      UploadedFileMapper uploadedFileMapper,
      KnowledgeBaseMapper knowledgeBaseMapper,
      KnowledgeBaseAuthorizationService authorizationService) {
    UploadedFileEntity file =
        uploadedFileMapper.selectOne(
            new QueryWrapper<UploadedFileEntity>().eq("document_id", documentId));
    KnowledgeFileVO result = null;
    if (file != null) {
      KnowledgeBaseEntity knowledgeBase = resolveKnowledgeBase(file, knowledgeBaseMapper);
      if (knowledgeBase == null || !authorizationService.canRead(knowledgeBase, user)) {
        throw new BaseException(ErrorCode.PERMISSION_DENIED, "无权访问该知识库文件");
      }
      result = KnowledgeAdminResponseMapper.toFileVO(file);
    }
    return result;
  }

  static boolean deleteAuthorizedFile(
      String documentId,
      UserContext user,
      UploadedFileMapper uploadedFileMapper,
      KnowledgeBaseMapper knowledgeBaseMapper,
      KnowledgeBaseAuthorizationService authorizationService,
      CrmVectorStore vectorStore,
      DocumentVectorChunkMapper chunkMapper,
      FileStorageService fileStorageService) {
    UploadedFileEntity file = uploadedFileMapper.selectByDocumentIdIncludingDeleted(documentId);
    boolean result = false;
    if (file != null) {
      KnowledgeBaseEntity knowledgeBase = resolveKnowledgeBase(file, knowledgeBaseMapper);
      if (knowledgeBase == null || !authorizationService.canWrite(knowledgeBase, user)) {
        throw new BaseException(ErrorCode.PERMISSION_DENIED, "无权删除该知识库文件");
      }
      if (vectorStore == null || chunkMapper == null) {
        throw new IllegalStateException("向量库或切片 Mapper 未装配，拒绝执行删除双清");
      }
      boolean alreadyDeleted = Boolean.TRUE.equals(file.getIsDeleted());
      long pendingChunkResidue =
          alreadyDeleted ? chunkMapper.countActiveByDocumentId(documentId) : 0L;
      if (!alreadyDeleted) {
        uploadedFileMapper.markDeletedByDocumentId(documentId);
      }
      cleanupDeletedFileArtifacts(documentId, vectorStore, chunkMapper, fileStorageService);
      result = !alreadyDeleted || pendingChunkResidue > 0L;
    }
    return result;
  }

  private static KnowledgeBaseEntity resolveKnowledgeBase(
      UploadedFileEntity file, KnowledgeBaseMapper knowledgeBaseMapper) {
    KnowledgeBaseEntity result = null;
    if (file.getKnowledgeBase() != null && !file.getKnowledgeBase().isBlank()) {
      try {
        result = knowledgeBaseMapper.selectById(Long.valueOf(file.getKnowledgeBase().strip()));
      } catch (NumberFormatException invalidKbId) {
        result = null;
      }
    }
    return result;
  }

  private static void cleanupDeletedFileArtifacts(
      String documentId,
      CrmVectorStore vectorStore,
      DocumentVectorChunkMapper chunkMapper,
      FileStorageService fileStorageService) {
    vectorStore.deleteByDocumentId(documentId);
    ImageAssetCleanup.deleteAssets(documentId, chunkMapper, fileStorageService);
    chunkMapper.deletePhysicallyByDocumentId(documentId);
  }
}
