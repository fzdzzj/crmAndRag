package com.slz.crm.platform.contract;

/**
 * 知识库来源引用：携带页/段锚点（chunkIndex/pageNo/chunkId），供前端匹配内联 {@code [n]} 引用并定位高亮。
 *
 * @param sourceType 来源类型（如 {@code pdf|docx|txt|md|excel|image|manual} 及业务实体枚举）
 * @param route 检索路由：{@code vector|keyword|hybrid|ocr}（用于评测归因）
 * @param filename 展示用文件名（含扩展名，不含路径）
 * @param documentId 文档主键
 * @param chunkId 切片主键
 * @param chunkIndex 切片序号（0 起）
 * @param pageNo PDF/长文页码（1 起；非分页文档为 null）
 * @param rowIndex Excel 行号（1 起；非表格为 null）
 * @param excerpt 命中片段文本（原样返回，供前端高亮）
 * @param relevanceScore 相似度得分（0~1，越大越相关）
 */
public record SourceReference(
    String sourceType,
    String route,
    String filename,
    String documentId,
    String chunkId,
    Integer chunkIndex,
    Integer pageNo,
    Integer rowIndex,
    String excerpt,
    Double relevanceScore) {}
