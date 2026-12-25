package com.slz.crm.server.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.slz.crm.knowledge.entity.UploadedFileEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 知识库上传文件表 Mapper。 */
@Mapper
public interface UploadedFileMapper extends BaseMapper<UploadedFileEntity> {

  /** 按文档业务键查询（显式绕过 @TableLogic，供删除/清理重试识别已软删墓碑行）。 */
  @Select("SELECT * FROM uploaded_file WHERE document_id = #{documentId} LIMIT 1")
  UploadedFileEntity selectByDocumentIdIncludingDeleted(@Param("documentId") String documentId);

  /**
   * 显式持久化逻辑删除：{@code updateById} 会跳过 {@code @TableLogic} 字段导致 is_deleted 永远为 0。
   *
   * @return 实际受影响行数（首次标记 1，已删除或不存在 0）
   */
  @Update(
      "UPDATE uploaded_file SET is_deleted = 1"
          + " WHERE document_id = #{documentId} AND is_deleted = 0")
  int markDeletedByDocumentId(@Param("documentId") String documentId);
}
