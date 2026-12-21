package com.slz.crm.server.service.impl;

import com.slz.crm.common.enumeration.DataScopeLevel;
import com.slz.crm.knowledge.embedding.EmbeddingService;
import com.slz.crm.knowledge.ingestion.BusinessActivityIngestionService;
import com.slz.crm.knowledge.ingestion.ContactTaskIngestionService;
import com.slz.crm.knowledge.ingestion.ContractIngestionService;
import com.slz.crm.knowledge.ingestion.CustomerIngestionService;
import com.slz.crm.knowledge.ingestion.SalesOpportunityIngestionService;
import com.slz.crm.knowledge.vector.CrmEntityVectorStore;
import com.slz.crm.platform.contract.RetrievalDefaults;
import com.slz.crm.platform.contract.SourceReference;
import com.slz.crm.platform.contract.UserContext;
import com.slz.crm.platform.contract.VectorSearchHit;
import com.slz.crm.platform.contract.VectorSearchRequest;
import com.slz.crm.server.ai.port.BusinessRetrievalPort;
import com.slz.crm.server.mapper.SysDeptMapper;
import com.slz.crm.server.mapper.UserMapper;
import com.slz.crm.server.service.DataScopeService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 业务数据语义检索服务（add-customer-semantic-retrieval 任务 3.1；add-business-activity-semantic-retrieval 任务
 * 3.1/3.2 多实体扩展；add-sales-opportunity-semantic-retrieval 任务 3.1/3.2
 * 三实体扩展；add-unified-business-semantic-retrieval 任务 4.1 **五业务实体**全覆盖）。
 *
 * <p>实现 {@link BusinessRetrievalPort}：**五业务实体**多路召回——客户公司（{@code CUSTOMER_COMPANY}，资源类型 {@code
 * customer_company}，owner 锚定 owner_id）、商业活动（{@code BUSINESS_ACTIVITY}，资源类型 {@code
 * business_activity}，owner 锚定 creator_id）、销售商机（{@code SALES_OPPORTUNITY}，资源类型 {@code
 * sales_opportunity}，owner 锚定 owner_id）、销售合同（{@code CONTRACT}，资源类型 {@code contract}，owner 锚定
 * owner_id）与跟进任务（{@code CONTACT_TASK}，资源类型 {@code contact_task}，owner 锚定
 * assignee_id）同轮检索，各自独立过权限闸档位 + 补充召回，向量落 {@code crm_entity} 集合（{@link CrmEntityVectorStore}）。
 *
 * <p>权限闸（与页面列表 SQL 同源，owner 锚定「页面看得到的检索得到」）：NONE 该实体零外发；ALL 仅 entityType filter； SELF/TAGE
 * ownerUserId=本人；DEPT ownerDeptId=本部门；DEPT_AND_CHILD 子树逐 deptId union；TAGE 补充召回对
 * TAGE/DEPT/DEPT_AND_CHILD 档恒开、共享补充召回对全部非 ALL 档恒开（{@link BusinessRetrievalScopeSupport}）。
 *
 * <p>五实体档位互相独立，五实体皆 NONE 时空返回。候选进入上下文前按实体分别校验向量命中的范围，并批量查询当前可读的 CRM 记录。
 *
 * <p>安全红线：无权业务数据绝不出现在检索结果；检索链路任何异常按空返回降级，不阻断 AiChat 主答。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BusinessRetrievalService implements BusinessRetrievalPort {

  /** 客户公司数据权限资源类型（DataScopeTablePermissions 冻结映射）。 */
  static final String CUSTOMER_RESOURCE_TYPE = "customer_company";

  /** 商业活动数据权限资源类型（DataScopeTablePermissions 冻结映射；SELF 用户字段 creator_id）。 */
  static final String BUSINESS_ACTIVITY_RESOURCE_TYPE = "business_activity";

  /** 销售商机数据权限资源类型（DataScopeTablePermissions 冻结映射；SELF 用户字段 creator_id+owner_id，业务归属锚 owner_id）。 */
  static final String SALES_OPPORTUNITY_RESOURCE_TYPE = "sales_opportunity";

  /** 销售合同数据权限资源类型（DataScopeTablePermissions 冻结映射；SELF 用户字段 creator_id+owner_id，业务归属锚 owner_id）。 */
  static final String CONTRACT_RESOURCE_TYPE = "contract";

  /**
   * 跟进任务数据权限资源类型（DataScopeTablePermissions 冻结映射；SELF 用户字段 creator_id+assignee_id，业务归属锚
   * assignee_id）。
   */
  static final String CONTACT_TASK_RESOURCE_TYPE = "contact_task";

  /** 向量 payload 的 entityType 键（B4 冻结，Qdrant keyword 等值过滤）。 */
  private static final String ENTITY_TYPE_KEY = "entityType";

  /** 向量 payload 的 resourceId 键（TAGE/共享补充召回逐 id 过滤用）。 */
  private static final String RESOURCE_ID_KEY = "resourceId";

  /** 客户向量 payload 的展示补充键（SourceReference.filename=company_name 所需）。 */
  private static final String COMPANY_NAME_KEY = "companyName";

  /** 商业活动向量 payload 的展示补充键（SourceReference.filename=活动标题所需）。 */
  private static final String TITLE_KEY = "title";

  /** 主 filter 的 owner 维度键。 */
  private static final String OWNER_USER_ID_KEY = "ownerUserId";

  /** 主 filter 的部门维度键。 */
  private static final String OWNER_DEPT_ID_KEY = "ownerDeptId";

  /** 来源引用 sourceType：客户公司（受控解冻增量）。 */
  private static final String SOURCE_TYPE_CUSTOMER = "CUSTOMER";

  /** 来源引用 sourceType：商业活动（受控解冻增量 2026-10-14）。 */
  private static final String SOURCE_TYPE_BUSINESS_ACTIVITY = "BUSINESS_ACTIVITY";

  /** 来源引用 sourceType：销售商机（受控解冻增量 2026-10-15）。 */
  private static final String SOURCE_TYPE_SALES_OPPORTUNITY = "SALES_OPPORTUNITY";

  /** 来源引用 sourceType：销售合同（受控解冻增量 2026-10-16）。 */
  private static final String SOURCE_TYPE_CONTRACT = "CONTRACT";

  /** 来源引用 sourceType：跟进任务（受控解冻增量 2026-10-16）。 */
  private static final String SOURCE_TYPE_CONTACT_TASK = "CONTACT_TASK";

  /** 注入上下文头部：向模型声明业务片段引用规则（编号接续知识库片段）。 */
  private static final String CONTEXT_HEADER =
      "【业务数据检索】以下是权限范围内的客户、商业活动、销售商机、合同与跟进任务数据片段；引用承重结论时在句尾使用 [编号]，" + "片段未支撑的内容不要编造来源。\n\n";

  /**
   * 单实体召回装配（任务 3.2）：entityType payload 值 + 数据权限资源类型 + documentId 前缀 + sourceType + filename 展示键。
   */
  private record RetrievalEntity(
      String payloadEntityType,
      String resourceType,
      String documentPrefix,
      String sourceType,
      String filenameKey) {}

  private static final List<RetrievalEntity> ENTITIES =
      List.of(
          new RetrievalEntity(
              CustomerIngestionService.ENTITY_TYPE,
              CUSTOMER_RESOURCE_TYPE,
              "CUSTOMER_COMPANY:",
              SOURCE_TYPE_CUSTOMER,
              COMPANY_NAME_KEY),
          new RetrievalEntity(
              BusinessActivityIngestionService.ENTITY_TYPE,
              BUSINESS_ACTIVITY_RESOURCE_TYPE,
              "BUSINESS_ACTIVITY:",
              SOURCE_TYPE_BUSINESS_ACTIVITY,
              TITLE_KEY),
          new RetrievalEntity(
              SalesOpportunityIngestionService.ENTITY_TYPE,
              SALES_OPPORTUNITY_RESOURCE_TYPE,
              "SALES_OPPORTUNITY:",
              SOURCE_TYPE_SALES_OPPORTUNITY,
              TITLE_KEY),
          new RetrievalEntity(
              ContractIngestionService.ENTITY_TYPE,
              CONTRACT_RESOURCE_TYPE,
              "CONTRACT:",
              SOURCE_TYPE_CONTRACT,
              TITLE_KEY),
          new RetrievalEntity(
              ContactTaskIngestionService.ENTITY_TYPE,
              CONTACT_TASK_RESOURCE_TYPE,
              "CONTACT_TASK:",
              SOURCE_TYPE_CONTACT_TASK,
              TITLE_KEY));

  private final CrmEntityVectorStore vectorStore;

  private final EmbeddingService embeddingService;

  private final DataScopeService dataScopeService;

  private final SysDeptMapper sysDeptMapper;

  private final UserMapper userMapper;
  private final BusinessRetrievalRowAccess rowAccess;

  @Override
  @SuppressWarnings("PMD.AvoidCatchingGenericException")
  // 向量/权限多源外呼，任何异常按零命中降级，不阻断 AiChat 主答链路（卡红线②）
  public BusinessRetrievalResult retrieve(BusinessRetrievalQuery query) {
    BusinessRetrievalResult result;
    if (query == null
        || query.userContext() == null
        || query.query() == null
        || query.query().isBlank()) {
      result = BusinessRetrievalResult.empty();
    } else if (!hasAnyScope(query.userContext())) {
      // 权限闸红线：五实体皆 NONE 级零外发——不 embed 不 search，空返回
      result = BusinessRetrievalResult.empty();
    } else {
      try {
        result = buildResult(searchWithPermissionGate(query), query.numberStart());
      } catch (Exception exception) {
        log.warn("业务数据检索失败，按零命中降级继续生成", exception);
        result = BusinessRetrievalResult.empty();
      }
    }
    return result;
  }

  /** 五实体档位任一方非 NONE 即可外发（逐实体闸门在 searchWithPermissionGate 内独立执行）。 */
  private boolean hasAnyScope(UserContext user) {
    boolean scoped = false;
    for (RetrievalEntity entity : ENTITIES) {
      if (scopeSupport().isScoped(scopeSupport().resolveLevel(user, entity.resourceType()))) {
        scoped = true;
        break;
      }
    }
    return scoped;
  }

  /** 档位协作类（无状态，逐次构造；dataScopeService 由本类持有）。 */
  private BusinessRetrievalScopeSupport scopeSupport() {
    return new BusinessRetrievalScopeSupport(dataScopeService, rowAccess);
  }

  /**
   * 五实体多路召回（任务 3.1/3.2/4.1）：逐实体按档位 filter 检索 + TAGE/共享补充召回 union；档位复核后合并去重（chunkId 取高分）、按相似度降序截断
   * topK。NONE 档实体零检索（既不发 embed 也不发 search）。
   *
   * @param query 检索查询
   * @return 合并排序截断后的命中列表
   */
  private List<VectorSearchHit> searchWithPermissionGate(BusinessRetrievalQuery query) {
    UserContext user = query.userContext();
    BusinessRetrievalScopeSupport support = scopeSupport();
    Map<String, DataScopeLevel> levels =
        Map.of(
            CUSTOMER_RESOURCE_TYPE, support.resolveLevel(user, CUSTOMER_RESOURCE_TYPE),
            BUSINESS_ACTIVITY_RESOURCE_TYPE,
                support.resolveLevel(user, BUSINESS_ACTIVITY_RESOURCE_TYPE),
            SALES_OPPORTUNITY_RESOURCE_TYPE,
                support.resolveLevel(user, SALES_OPPORTUNITY_RESOURCE_TYPE),
            CONTRACT_RESOURCE_TYPE, support.resolveLevel(user, CONTRACT_RESOURCE_TYPE),
            CONTACT_TASK_RESOURCE_TYPE, support.resolveLevel(user, CONTACT_TASK_RESOURCE_TYPE));
    Map<String, List<VectorSearchHit>> candidates = new LinkedHashMap<>();
    boolean anyScope = false;
    for (DataScopeLevel level : levels.values()) {
      anyScope = anyScope || support.isScoped(level);
    }
    if (anyScope) {
      float[] vector = embeddingService.embed(query.query());
      for (RetrievalEntity entity : ENTITIES) {
        DataScopeLevel level = levels.get(entity.resourceType());
        if (support.isScoped(level)) {
          List<VectorSearchHit> hits = searchEntity(query, user, entity, level, vector);
          List<VectorSearchHit> scoped =
              support.validateCandidates(
                  hits, user, entity.payloadEntityType(), entity.resourceType(), level);
          if (!scoped.isEmpty()) {
            candidates.put(entity.resourceType(), scoped);
          }
        }
      }
    }
    return dedupeSortTruncate(support.filterLiveRows(candidates, user), query.topK());
  }

  /** 单实体权限闸检索：主检索按档位 filter + TAGE/共享补充召回 union。 */
  private List<VectorSearchHit> searchEntity(
      BusinessRetrievalQuery query,
      UserContext user,
      RetrievalEntity entity,
      DataScopeLevel level,
      float[] vector) {
    List<VectorSearchHit> hits = new ArrayList<>();
    if (level == DataScopeLevel.ALL) {
      hits.addAll(search(query, vector, Map.of(ENTITY_TYPE_KEY, entity.payloadEntityType())));
    } else {
      if (level == DataScopeLevel.SELF || level == DataScopeLevel.TAGE) {
        hits.addAll(search(query, vector, ownerFilter(entity, user.userId())));
      } else if (level == DataScopeLevel.DEPT) {
        hits.addAll(search(query, vector, deptFilter(entity, user.deptId())));
      } else if (level == DataScopeLevel.DEPT_AND_CHILD) {
        for (Long deptId : resolveSubtreeDeptIds(user.deptId())) {
          hits.addAll(search(query, vector, deptFilter(entity, deptId)));
        }
      }
      if (level == DataScopeLevel.TAGE
          || level == DataScopeLevel.DEPT
          || level == DataScopeLevel.DEPT_AND_CHILD) {
        // TAGE 补充召回：TAGE/DEPT/DEPT_AND_CHILD 档恒开——对齐页面列表 SQL「部门归属 OR 标签资源 OR 显式共享」
        // 超集不变量（DataScopeServiceImpl#addDeptScopeCondition）；SELF 不补（SQL 层 SELF 无 tage）
        for (Long resourceId :
            dataScopeService.getTageResourceIds(user.roleId(), entity.resourceType())) {
          hits.addAll(search(query, vector, resourceFilter(entity, resourceId)));
        }
      }
      // 共享补充召回：全部非 ALL 档恒开（镜像 canReadResource shared 判权）
      for (Long resourceId :
          dataScopeService.getSharedResourceIds(
              user.userId(), user.roleId(), entity.resourceType())) {
        hits.addAll(search(query, vector, resourceFilter(entity, resourceId)));
      }
    }
    return hits;
  }

  /**
   * 单路向量检索：filter 走 B4 冻结约定（String→keyword / Long→longValue 等值匹配）； minScore
   * 与知识库同源（RetrievalDefaults.MIN_SCORE），topK 透传调用方配置。
   */
  private List<VectorSearchHit> search(
      BusinessRetrievalQuery query, float[] vector, Map<String, Object> filter) {
    List<VectorSearchHit> hits =
        vectorStore.search(
            new VectorSearchRequest(vector, query.topK(), RetrievalDefaults.MIN_SCORE, filter));
    return hits == null ? List.of() : hits;
  }

  /** DEPT_AND_CHILD 子树解析（含根部门；{@link DataScopeDepartmentResolver} 同包协作类）。 */
  private List<Long> resolveSubtreeDeptIds(Long deptId) {
    return new DataScopeDepartmentResolver(sysDeptMapper, userMapper)
        .resolveDepartmentSubtreeIds(deptId);
  }

  /** 合并去重：同 chunkId 取最高分（merge 语义），相似度降序后截断 topK。 */
  private List<VectorSearchHit> dedupeSortTruncate(List<VectorSearchHit> hits, int topK) {
    Map<String, VectorSearchHit> unique = new LinkedHashMap<>();
    for (VectorSearchHit hit : hits) {
      unique.merge(hit.chunkId(), hit, (a, b) -> a.score() >= b.score() ? a : b);
    }
    return unique.values().stream()
        .sorted((a, b) -> Double.compare(b.score(), a.score()))
        .limit(topK)
        .toList();
  }

  /** 组装面向模型的上下文与来源引用（五实体混合命中统一编号，自 numberStart 接续知识库片段）。 */
  private BusinessRetrievalResult buildResult(List<VectorSearchHit> hits, int numberStart) {
    BusinessRetrievalResult result;
    if (hits.isEmpty()) {
      result = BusinessRetrievalResult.empty();
    } else {
      StringBuilder context = new StringBuilder(CONTEXT_HEADER);
      List<SourceReference> sources = new ArrayList<>();
      int number = numberStart;
      for (VectorSearchHit hit : hits) {
        context.append('[').append(number).append("] ").append(hit.text()).append('\n');
        sources.add(toSourceReference(hit));
        number++;
      }
      result =
          new BusinessRetrievalResult(context.toString().trim(), List.copyOf(sources), hits.size());
    }
    return result;
  }

  /**
   * 来源引用映射（任务 3.2/4.1，受控解冻增量）：按命中 payload 的 entityType 判源——客户公司 {@code
   * CUSTOMER}（documentId=客户主键、filename=company_name）；商业活动 {@code
   * BUSINESS_ACTIVITY}（documentId=活动主键、filename=活动标题）；销售商机 {@code
   * SALES_OPPORTUNITY}（documentId=商机主键、filename=商机名称）；销售合同 {@code
   * CONTRACT}（documentId=合同主键、filename=合同名称）；跟进任务 {@code
   * CONTACT_TASK}（documentId=任务主键、filename=任务标题）。
   */
  private SourceReference toSourceReference(VectorSearchHit hit) {
    Map<String, Object> metadata = hit.metadata();
    RetrievalEntity entity = resolveEntity(metadata);
    Object resourceId = metadata == null ? null : metadata.get(RESOURCE_ID_KEY);
    String documentId =
        resourceId == null
            ? stripDocumentPrefix(entity, hit.documentId())
            : String.valueOf(resourceId);
    Object display = metadata == null ? null : metadata.get(entity.filenameKey());
    String name =
        display == null || String.valueOf(display).isBlank() ? documentId : String.valueOf(display);
    return new SourceReference(
        entity.sourceType(),
        "vector",
        name,
        documentId,
        hit.chunkId(),
        0,
        null,
        null,
        hit.text(),
        hit.score());
  }

  /** 命中 payload 的 entityType 判源；缺失或未知值回退客户公司口径（与既有单一实体行为一致）。 */
  private RetrievalEntity resolveEntity(Map<String, Object> metadata) {
    RetrievalEntity result = ENTITIES.get(0);
    Object entityType = metadata == null ? null : metadata.get(ENTITY_TYPE_KEY);
    if (entityType != null) {
      for (RetrievalEntity entity : ENTITIES) {
        if (entity.payloadEntityType().equals(String.valueOf(entityType))) {
          result = entity;
          break;
        }
      }
    }
    return result;
  }

  private String stripDocumentPrefix(RetrievalEntity entity, String documentId) {
    String result = documentId;
    if (documentId != null && documentId.startsWith(entity.documentPrefix())) {
      result = documentId.substring(entity.documentPrefix().length());
    }
    return result;
  }

  private Map<String, Object> ownerFilter(RetrievalEntity entity, Long userId) {
    Map<String, Object> filter = baseFilter(entity);
    filter.put(OWNER_USER_ID_KEY, userId);
    return filter;
  }

  private Map<String, Object> deptFilter(RetrievalEntity entity, Long deptId) {
    Map<String, Object> filter = baseFilter(entity);
    filter.put(OWNER_DEPT_ID_KEY, deptId);
    return filter;
  }

  private Map<String, Object> resourceFilter(RetrievalEntity entity, Long resourceId) {
    Map<String, Object> filter = baseFilter(entity);
    filter.put(RESOURCE_ID_KEY, resourceId);
    return filter;
  }

  private Map<String, Object> baseFilter(RetrievalEntity entity) {
    Map<String, Object> filter = new LinkedHashMap<>();
    filter.put(ENTITY_TYPE_KEY, entity.payloadEntityType());
    return filter;
  }
}
