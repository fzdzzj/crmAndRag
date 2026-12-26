package com.slz.crm.integration.knowledge;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.slz.crm.common.enumeration.DataScopeLevel;
import com.slz.crm.integration.RoleTokenSupport;
import com.slz.crm.knowledge.retrieval.KnowledgeRetrievalServiceImpl;
import com.slz.crm.knowledge.vector.InMemoryVectorStore;
import com.slz.crm.platform.contract.SourceReference;
import com.slz.crm.platform.contract.UserContext;
import com.slz.crm.platform.contract.UserContextHolder;
import com.slz.crm.platform.contract.VectorSearchHit;
import com.slz.crm.platform.contract.VectorSearchRequest;
import com.slz.crm.server.ai.port.KnowledgeRetrievalPort;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.MySQLContainer;

/**
 * GET/DELETE /knowledge/files/{id} 授权与删除一致性验收 IT。
 *
 * <p>隔离 MySQL 8.0.36（Testcontainers + Flyway 全量迁移）＋真实 HTTP（随机端口）＋只监听 127.0.0.1 的 embedding 替身；
 * 不连接外部模型、不连业务库、不读真实凭据。所有账号/知识库/文档均为本轮合成的确定性数据。
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.flyway.enabled=true",
      "auto-table.mode=none",
      "permission.sync.enabled=false",
      "data.init.enabled=false",
      "rag.vector-store.provider=in-memory",
      "knowledge.storage.provider=in-memory",
      "rag.query.derived-questions.enabled=false",
      "rag.retrieval.admin-vector.enabled=false",
      "knowledge.qdrant.initialize-on-startup=false",
      "crm.ai.scheduled-enabled=false",
      "platform.dynamic-config.cache-enabled=false",
      "rag.reingest.trigger=",
      "rag.reingest.operator-id=",
      "spring.ai.dashscope.api-key=local-stub-key",
      "platform.ai.model.provider=dashscope",
      "platform.ai.model.api-key=local-stub-key",
      "platform.ai.model.connect-timeout-seconds=5",
      "platform.ai.model.timeout-seconds=30",
      "mybatis-plus.configuration.log-impl=${KB_IT_MYBATIS_LOG:org.apache.ibatis.logging.nologging.NoLoggingImpl}"
    })
@ActiveProfiles("test")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class KnowledgeFileAuthorizationDeleteConsistencyIT {

  private static final long ROLE_900 = 9101L;
  private static final long ROLE_NO_900 = 9102L;
  private static final long U_OWNER = 9101L;
  private static final long U_EDITOR = 9102L;
  private static final long U_MEMBER_OWNER = 9103L;
  private static final long U_READER = 9104L;
  private static final long U_OUTSIDER = 9105L;
  private static final long U_PUBLIC_READER = 9106L;
  private static final long U_NO900 = 9107L;
  private static final long KB_PRIVATE = 9201L;
  private static final long KB_PUBLIC = 9202L;
  private static final EmbeddingStub STUB = new EmbeddingStub();
  private static MySQLContainer<?> mysql;

  private final ObjectMapper mapper =
      new ObjectMapper().findAndRegisterModules().enable(SerializationFeature.INDENT_OUTPUT);
  private final HttpClient http =
      HttpClient.newBuilder()
          .version(HttpClient.Version.HTTP_1_1)
          .connectTimeout(Duration.ofSeconds(10))
          .build();
  private final Map<String, Boolean> checks = new LinkedHashMap<>();
  private final Map<String, Object> details = new LinkedHashMap<>();
  private final List<String> checkFailures = new ArrayList<>();

  @Autowired private JdbcTemplate jdbc;
  @Autowired private TestRestTemplate rest;
  @Autowired private KnowledgeRetrievalServiceImpl retrievalService;
  @LocalServerPort private int port;
  @MockitoSpyBean private InMemoryVectorStore vectorStore;

  private Path evidenceDir;
  private String baseUrl;

  @DynamicPropertySource
  static void register(DynamicPropertyRegistry registry) {
    assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "Docker 不可用：跳过真库文件删除验收");
    STUB.start();
    mysql =
        new MySQLContainer<>("mysql:8.0.36")
            .withDatabaseName("crm_kb_file_auth_delete")
            .withUsername("crm")
            .withPassword("crm_kb_delete_pwd");
    mysql.start();
    registry.add("spring.datasource.url", mysql::getJdbcUrl);
    registry.add("spring.datasource.username", mysql::getUsername);
    registry.add("spring.datasource.password", mysql::getPassword);
    registry.add("spring.datasource.driver-class-name", mysql::getDriverClassName);
    registry.add("spring.ai.dashscope.base-url", () -> STUB.baseUrl());
    registry.add("spring.ai.dashscope.chat.base-url", () -> STUB.baseUrl());
    registry.add("spring.ai.dashscope.embedding.base-url", () -> STUB.baseUrl());
    registry.add("platform.ai.model.base-url", () -> STUB.baseUrl() + "/v1");
    registry.add(
        "platform.ai.model.image-embedding-endpoint", () -> STUB.baseUrl() + "/image-embed");
  }

  @AfterAll
  static void stopInfrastructure() {
    if (mysql != null) {
      mysql.stop();
    }
    STUB.close();
  }

  @Test
  void knowledgeFileAuthorizationAndDeleteConsistencyAcceptance() throws Exception {
    evidenceDir =
        Path.of(System.getProperty("kbdel.evidence.dir", "target/kbdel-evidence")).toAbsolutePath();
    Files.createDirectories(evidenceDir);
    baseUrl = "http://127.0.0.1:" + port;
    try {
      runScenario();
    } finally {
      writeEvidence();
    }
    assertTrue(checkFailures.isEmpty(), "验收检查失败: " + checkFailures);
  }

  private void runScenario() throws Exception {
    seed();
    details.put("http_base_url", baseUrl);
    details.put("mysql_version", jdbc.queryForObject("SELECT VERSION()", String.class));
    details.put("database", jdbc.queryForObject("SELECT DATABASE()", String.class));
    details.put(
        "synth_users",
        List.of(U_OWNER, U_EDITOR, U_MEMBER_OWNER, U_READER, U_OUTSIDER, U_PUBLIC_READER, U_NO900));
    details.put("synth_kbs", List.of(KB_PRIVATE, KB_PUBLIC));
    details.put(
        "effective_embedding_url",
        Map.of(
            "spring.ai.dashscope.embedding.base-url",
            STUB.baseUrl(),
            "spring.ai.dashscope.base-url",
            STUB.baseUrl(),
            "expected_path_suffix",
            "/api/v1/services/embeddings/text-embedding/text-embedding",
            "platform.ai.model.base-url_note",
            "仅 CompatibleModeSupport（compatible-mode/stream/vision）消费；native embedding 由 spring.ai.dashscope.embedding.base-url 优先、回退 spring.ai.dashscope.base-url"));

    String docMain = upload(U_OWNER, KB_PRIVATE, "kb-main.md", "KBDELMAIN918273 私有主文档内容，用于授权读取矩阵。");
    String docOwnerDel =
        upload(U_OWNER, KB_PRIVATE, "kb-owner-del.md", "KBDELOWNERDEL918273 负责人可删除文档内容。");
    String docEditorDel =
        upload(U_OWNER, KB_PRIVATE, "kb-editor-del.md", "KBDELEDITORDEL918273 编辑可删除文档内容。");
    String docMemberOwnerDel =
        upload(
            U_OWNER, KB_PRIVATE, "kb-member-owner-del.md", "KBDELMEMBEROWNER918273 成员负责人可删除文档内容。");
    String docPublic =
        upload(U_OWNER, KB_PUBLIC, "kb-public.md", "KBDELPUBLIC918273 公开知识库文档内容，仅可读不可删。");
    details.put(
        "documents",
        Map.of(
            "main", docMain,
            "ownerDel", docOwnerDel,
            "editorDel", docEditorDel,
            "memberOwnerDel", docMemberOwnerDel,
            "public", docPublic));

    checkEmbeddingStubEvidence();
    runAuthorizationMatrix(docMain, docOwnerDel, docEditorDel, docMemberOwnerDel, docPublic);
    String docDeleted = runDeleteConsistency(docMain, docOwnerDel);
    runFaultInjection();
    runInFlightReingestRace();
    runDeletedKnowledgeBaseBoundary(docMain);
    details.put("deleted_doc_checked", docDeleted);
    details.put("adjacent_scope_evidence", adjacentScopeEvidence());
  }

  private void seed() {
    jdbc.update(
        "DELETE FROM knowledge_base_member WHERE knowledge_base_id IN (?, ?)",
        KB_PRIVATE,
        KB_PUBLIC);
    jdbc.update("DELETE FROM knowledge_base WHERE id IN (?, ?)", KB_PRIVATE, KB_PUBLIC);
    jdbc.update("DELETE FROM sys_user WHERE id BETWEEN 9101 AND 9107");
    jdbc.update("DELETE FROM sys_role WHERE id IN (?, ?)", ROLE_900, ROLE_NO_900);
    jdbc.update("DELETE FROM role_permissions WHERE role_id IN (?, ?)", ROLE_900, ROLE_NO_900);
    jdbc.execute(
        "INSERT IGNORE INTO permissions (id, permissions_name, permissions_desc) "
            + "VALUES (900, 'KNOWLEDGE_ADMIN_MANAGE', '知识库管理')");
    jdbc.update(
        "INSERT INTO sys_role (id, role_name, role_desc, create_time) VALUES (?, 'kb-900', '900 合成角色', NOW())",
        ROLE_900);
    jdbc.update(
        "INSERT INTO sys_role (id, role_name, role_desc, create_time) VALUES (?, 'kb-no-900', '无 900 合成角色', NOW())",
        ROLE_NO_900);
    jdbc.update("INSERT INTO role_permissions (role_id, permissions_id) VALUES (?, 900)", ROLE_900);
    insertUser(U_OWNER, ROLE_900, "owner");
    insertUser(U_EDITOR, ROLE_900, "editor");
    insertUser(U_MEMBER_OWNER, ROLE_900, "member-owner");
    insertUser(U_READER, ROLE_900, "reader");
    insertUser(U_OUTSIDER, ROLE_900, "outsider");
    insertUser(U_PUBLIC_READER, ROLE_900, "public-reader");
    insertUser(U_NO900, ROLE_NO_900, "no900");
    jdbc.update(
        "INSERT INTO knowledge_base (id, name, display_name, owner_user_id, visibility, is_deleted) "
            + "VALUES (?, 'kb-private-synth', '合成私库', ?, 'PRIVATE', 0)",
        KB_PRIVATE,
        "user:" + U_OWNER);
    jdbc.update(
        "INSERT INTO knowledge_base (id, name, display_name, owner_user_id, visibility, is_deleted) "
            + "VALUES (?, 'kb-public-synth', '合成公开库', ?, 'PUBLIC', 0)",
        KB_PUBLIC,
        "user:" + U_OWNER);
    jdbc.update(
        "INSERT INTO knowledge_base_member (knowledge_base_id, user_id, member_role, is_deleted) "
            + "VALUES (?, ?, 'EDITOR', 0), (?, ?, 'OWNER', 0), (?, ?, 'READER', 0)",
        KB_PRIVATE,
        "user:" + U_EDITOR,
        KB_PRIVATE,
        "user:" + U_MEMBER_OWNER,
        KB_PRIVATE,
        "user:" + U_READER);
    jdbc.update(
        "INSERT INTO dynamic_config_item (config_key, namespace, value_type, config_value, description, version, is_deleted) "
            + "VALUES ('rag.retrieval.query-rewrite.enabled', 'rag.retrieval', 'BOOLEAN', 'false', '验收关闭查询改写外呼', 1, 0) "
            + "ON DUPLICATE KEY UPDATE config_value='false', is_deleted=0");
    jdbc.update(
        "INSERT INTO dynamic_config_item (config_key, namespace, value_type, config_value, description, version, is_deleted) "
            + "VALUES ('rag.retrieval.admin-vector.enabled', 'rag.retrieval', 'BOOLEAN', 'false', '验收保持管理向量开关关闭', 1, 0) "
            + "ON DUPLICATE KEY UPDATE config_value='false', is_deleted=0");
  }

  private void insertUser(long userId, long roleId, String tag) {
    jdbc.update(
        "INSERT INTO sys_user (id, password, real_name, phone, email, role_id, dept_id, status, create_time) "
            + "VALUES (?, 'e10adc3949ba59abbe56e057f20f883e', ?, ?, ?, ?, 1, 1, NOW())",
        userId,
        "kbdel-" + tag,
        "1390091" + String.format("%04d", userId % 10000),
        tag + "-" + userId + "@synth.local",
        roleId);
  }

  private String upload(long userId, long kbId, String filename, String content) throws Exception {
    MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
    form.add("kbId", String.valueOf(kbId));
    ByteArrayResource resource =
        new ByteArrayResource(content.getBytes(StandardCharsets.UTF_8)) {
          @Override
          public String getFilename() {
            return filename;
          }
        };
    HttpHeaders partHeaders = new HttpHeaders();
    partHeaders.setContentType(MediaType.TEXT_PLAIN);
    form.add("file", new HttpEntity<>(resource, partHeaders));
    HttpHeaders headers = new HttpHeaders();
    headers.set("token", tokenOf(userId));
    headers.setContentType(MediaType.MULTIPART_FORM_DATA);
    ResponseEntity<String> response =
        rest.exchange(
            "/knowledge/files", HttpMethod.POST, new HttpEntity<>(form, headers), String.class);
    JsonNode body = mapper.readTree(Objects.requireNonNull(response.getBody()));
    JsonNode data = body.path("data");
    String documentId = data.path("documentId").asText();
    check(
        "upload_" + filename + "_success",
        response.getStatusCode().is2xxSuccessful()
            && body.path("code").asInt() == 1
            && !documentId.isBlank());
    details.put(
        "upload_" + filename,
        Map.of(
            "documentId",
            documentId,
            "chunkCount",
            data.path("chunkCount").asInt(),
            "vectorCount",
            data.path("vectorCount").asInt()));
    return documentId;
  }

  private void checkEmbeddingStubEvidence() {
    List<Map<String, Object>> calls = STUB.callsSnapshot();
    boolean sawEmbedding =
        calls.stream()
            .anyMatch(
                c ->
                    String.valueOf(c.get("path"))
                        .endsWith("/api/v1/services/embeddings/text-embedding/text-embedding"));
    boolean loopbackOnly = calls.stream().allMatch(c -> "127.0.0.1".equals(c.get("remoteAddress")));
    boolean hostLoopback =
        calls.stream().allMatch(c -> String.valueOf(c.get("host")).startsWith("127.0.0.1:"));
    boolean noUnexpected = calls.stream().allMatch(c -> Boolean.TRUE.equals(c.get("expected")));
    details.put("stub_call_count", calls.size());
    details.put("stub_calls_sample", calls.subList(0, Math.min(8, calls.size())));
    details.put("stub_loopback_only", loopbackOnly);
    details.put("stub_paths", calls.stream().map(c -> c.get("path")).distinct().toList());
    check("embedding_request_observed_at_loopback_stub", sawEmbedding);
    check("all_observed_model_calls_loopback_only", loopbackOnly && hostLoopback);
    check("embedding_stub_no_unexpected_external_path", noUnexpected);
  }

  private void runAuthorizationMatrix(
      String docMain,
      String docOwnerDel,
      String docEditorDel,
      String docMemberOwnerDel,
      String docPublic)
      throws Exception {
    expectGet("owner_private", U_OWNER, docMain, true, "private");
    expectGet("editor_private", U_EDITOR, docMain, true, "private");
    expectGet("member_owner_private", U_MEMBER_OWNER, docMain, true, "private");
    expectGet("reader_private", U_READER, docMain, true, "private");
    expectGet("outsider_900_private", U_OUTSIDER, docMain, false, "private");
    expectGet("public_reader_public", U_PUBLIC_READER, docPublic, true, "public");
    expectGet("outsider_900_public", U_OUTSIDER, docPublic, true, "public");
    expectGet("missing_900_public", U_NO900, docPublic, false, "public");

    expectDeleteDenied("outsider_900_private", U_OUTSIDER, docMain, KB_PRIVATE);
    expectDeleteDenied("reader_private", U_READER, docMain, KB_PRIVATE);
    expectDeleteDenied("public_reader_public", U_PUBLIC_READER, docPublic, KB_PUBLIC);
    expectDeleteDenied("missing_900_public", U_NO900, docPublic, KB_PUBLIC);

    expectDeleteAllowed("owner", U_OWNER, docOwnerDel, KB_PRIVATE);
    expectDeleteAllowed("editor", U_EDITOR, docEditorDel, KB_PRIVATE);
    expectDeleteAllowed("member_owner", U_MEMBER_OWNER, docMemberOwnerDel, KB_PRIVATE);
  }

  private void expectGet(String tag, long userId, String docId, boolean allowed, String kbKind)
      throws Exception {
    Map<String, Object> before = snapshot(docId, kbKind.equals("public") ? KB_PUBLIC : KB_PRIVATE);
    HttpResult result = call("GET", "/knowledge/files/" + docId, userId, null, null);
    Map<String, Object> after = snapshot(docId, kbKind.equals("public") ? KB_PUBLIC : KB_PRIVATE);
    boolean ok =
        allowed
            ? result.code == 1 && docId.equals(result.data.path("documentId").asText())
            : result.code == 12002;
    check("GET_" + tag + "_expected_" + (allowed ? "allow" : "deny12002"), ok);
    check("GET_" + tag + "_no_state_change", before.equals(after));
    details.put(
        "GET_" + tag,
        Map.of(
            "http",
            result.httpStatus,
            "code",
            result.code,
            "dataPresent",
            !result.data.isMissingNode() && !result.data.isNull()));
  }

  private void expectDeleteDenied(String tag, long userId, String docId, long kbId)
      throws Exception {
    Map<String, Object> before = snapshot(docId, kbId);
    HttpResult result = call("DELETE", "/knowledge/files/" + docId, userId, null, null);
    Map<String, Object> after = snapshot(docId, kbId);
    check("DELETE_" + tag + "_denied12002", result.code == 12002);
    check("DELETE_" + tag + "_file_chunks_vectors_unchanged", before.equals(after));
    details.put(
        "DELETE_" + tag,
        Map.of("http", result.httpStatus, "code", result.code, "before", before, "after", after));
  }

  private void expectDeleteAllowed(String tag, long userId, String docId, long kbId)
      throws Exception {
    HttpResult result = call("DELETE", "/knowledge/files/" + docId, userId, null, null);
    Map<String, Object> after = snapshot(docId, kbId);
    check("DELETE_" + tag + "_success", result.code == 1 && result.data.asBoolean());
    check(
        "DELETE_" + tag + "_metadata_marked_deleted",
        Integer.valueOf(1).equals(((Number) fileRow(docId).get("is_deleted")).intValue()));
    check("DELETE_" + tag + "_chunks_zero", Integer.valueOf(0).equals(after.get("chunkCount")));
    check("DELETE_" + tag + "_vectors_zero", Integer.valueOf(0).equals(after.get("vectorCount")));
    HttpResult detail = call("GET", "/knowledge/files/" + docId, userId, null, null);
    check(
        "DELETE_" + tag + "_detail_null_after",
        detail.code == 1 && (detail.data.isNull() || detail.data.isMissingNode()));
    details.put("DELETE_ALLOW_" + tag, Map.of("code", result.code, "after", after));
  }

  private String runDeleteConsistency(String docMain, String docOwnerDel) throws Exception {
    // 复用已删除的 docOwnerDel 作为「已删文件」复验对象；另上传一篇独立文档捕获完整前后状态与 SQL 日志。
    String marker = "KBDELCONSISTENCY564738";
    String doc = upload(U_OWNER, KB_PRIVATE, "kb-consistency.md", marker + " 删除一致性文档正文，用于复现元数据残留。");
    Map<String, Object> before = snapshot(doc, KB_PRIVATE);
    HttpResult delete = call("DELETE", "/knowledge/files/" + doc, U_OWNER, null, null);
    Map<String, Object> after = snapshot(doc, KB_PRIVATE);
    details.put(
        "delete_consistency",
        Map.of("documentId", doc, "before", before, "after", after, "response", delete.rawJson));
    check("delete_consistency_response_success", delete.code == 1 && delete.data.asBoolean());
    check(
        "delete_consistency_is_deleted_persisted",
        Integer.valueOf(1).equals(((Number) fileRow(doc).get("is_deleted")).intValue()));
    check(
        "delete_consistency_chunks_physically_zero",
        Integer.valueOf(0).equals(after.get("chunkCount")));
    check("delete_consistency_vectors_zero", Integer.valueOf(0).equals(after.get("vectorCount")));
    HttpResult deletedDetail = call("GET", "/knowledge/files/" + doc, U_OWNER, null, null);
    check(
        "deleted_file_GET_returns_null_metadata",
        deletedDetail.code == 1
            && (deletedDetail.data.isNull() || deletedDetail.data.isMissingNode()));
    check("deleted_file_list_excludes", !listContains(U_OWNER, KB_PRIVATE, doc));
    check("deleted_file_sparse_recall_absent", noSparseCandidateContains(U_OWNER, marker));
    check("deleted_file_vector_recall_absent", !vectorRecallDocumentIds(marker).contains(doc));
    Map<String, Object> deletedBefore = snapshot(doc, KB_PRIVATE);
    HttpResult repeatDelete = call("DELETE", "/knowledge/files/" + doc, U_OWNER, null, null);
    Map<String, Object> deletedAfter = snapshot(doc, KB_PRIVATE);
    check(
        "deleted_file_repeat_delete_idempotent_no_change",
        repeatDelete.code == 1
            && !repeatDelete.data.asBoolean()
            && deletedBefore.equals(deletedAfter));
    details.put("deleted_file_repeat_delete", repeatDelete.rawJson);

    // 已成功删除的 docOwnerDel 也验证 GET 为空、list/召回不出现。
    HttpResult ownerDelDetail = call("GET", "/knowledge/files/" + docOwnerDel, U_OWNER, null, null);
    check(
        "deleted_owner_doc_GET_null",
        ownerDelDetail.data.isNull() || ownerDelDetail.data.isMissingNode());
    check("deleted_owner_doc_list_excludes", !listContains(U_OWNER, KB_PRIVATE, docOwnerDel));
    details.put("main_doc_still_active", snapshot(docMain, KB_PRIVATE));
    return doc;
  }

  private void runFaultInjection() throws Exception {
    String markerA = "KBFAULTINJECTIONA112233";
    String markerB = "KBFAULTKEEPB445566";
    String docA = upload(U_OWNER, KB_PRIVATE, "kb-fault-a.md", markerA + " 注入向量删除失败的文档 A 正文。");
    String docB = upload(U_OWNER, KB_PRIVATE, "kb-fault-b.md", markerB + " 重试不得误清的对照文档 B 正文。");
    Map<String, Object> bBefore = snapshot(docB, KB_PRIVATE);
    details.put("fault_injection_docs", Map.of("docA", docA, "docB", docB));
    doThrow(new IllegalStateException("injected-vector-delete-failure"))
        .when(vectorStore)
        .deleteByDocumentId(docA);
    HttpResult failedDelete = call("DELETE", "/knowledge/files/" + docA, U_OWNER, null, null);
    Map<String, Object> aAfterFailure = snapshot(docA, KB_PRIVATE);
    Map<String, Object> bAfterFailure = snapshot(docB, KB_PRIVATE);
    details.put(
        "fault_injection_failed_delete",
        Map.of(
            "response",
            failedDelete.rawJson,
            "docA_after",
            aAfterFailure,
            "docB_after",
            bAfterFailure));
    check("fault_delete_returns_error_not_success", failedDelete.code != 1);
    check(
        "fault_delete_metadata_persisted_deleted",
        Integer.valueOf(1).equals(((Number) fileRow(docA).get("is_deleted")).intValue()));
    check(
        "fault_delete_chunks_remain_until_retry",
        ((Number) aAfterFailure.get("chunkCount")).intValue() > 0);
    check(
        "fault_delete_vectors_remain_index_points",
        ((Number) aAfterFailure.get("vectorCount")).intValue() > 0);
    check(
        "fault_delete_detail_hidden",
        nullOrMissing(call("GET", "/knowledge/files/" + docA, U_OWNER, null, null)));
    check("fault_delete_list_excludes", !listContains(U_OWNER, KB_PRIVATE, docA));
    check("fault_delete_sparse_recall_hidden", noSparseCandidateContains(U_OWNER, markerA));
    check("fault_delete_vector_recall_hidden", !vectorRecallDocumentIds(markerA).contains(docA));
    check("fault_delete_other_doc_untouched", bBefore.equals(bAfterFailure));

    doCallRealMethod().when(vectorStore).deleteByDocumentId(docA);
    HttpResult retryDelete = call("DELETE", "/knowledge/files/" + docA, U_OWNER, null, null);
    Map<String, Object> aAfterRetry = snapshot(docA, KB_PRIVATE);
    Map<String, Object> bAfterRetry = snapshot(docB, KB_PRIVATE);
    details.put(
        "fault_injection_retry",
        Map.of(
            "response", retryDelete.rawJson, "docA_after", aAfterRetry, "docB_after", bAfterRetry));
    check("fault_retry_success", retryDelete.code == 1 && retryDelete.data.asBoolean());
    check("fault_retry_chunks_zero", Integer.valueOf(0).equals(aAfterRetry.get("chunkCount")));
    check("fault_retry_vectors_zero", Integer.valueOf(0).equals(aAfterRetry.get("vectorCount")));
    check(
        "fault_retry_metadata_stays_deleted",
        Integer.valueOf(1).equals(((Number) fileRow(docA).get("is_deleted")).intValue()));
    check("fault_retry_does_not_touch_other_doc", bBefore.equals(bAfterRetry));
    check(
        "fault_retry_detail_still_hidden",
        nullOrMissing(call("GET", "/knowledge/files/" + docA, U_OWNER, null, null)));
    check("fault_retry_list_still_excludes", !listContains(U_OWNER, KB_PRIVATE, docA));
    check("fault_retry_sparse_recall_still_hidden", noSparseCandidateContains(U_OWNER, markerA));
    check(
        "fault_retry_vector_recall_still_hidden", !vectorRecallDocumentIds(markerA).contains(docA));
  }

  private void runInFlightReingestRace() throws Exception {
    String marker = "KBRACEREINGEST778899";
    String docRace = upload(U_OWNER, KB_PRIVATE, "kb-race.md", marker + " 同文档重建任务与删除并发验收正文。");
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    STUB.armBlockNextEmbedding(entered, release);
    ExecutorService pool = Executors.newSingleThreadExecutor();
    CompletableFuture<HttpResult> reingestFuture =
        CompletableFuture.supplyAsync(
            () -> {
              try {
                return call(
                    "POST", "/knowledge/files/" + docRace + "/reingest", U_OWNER, null, null);
              } catch (Exception exception) {
                throw new IllegalStateException(exception);
              }
            },
            pool);
    boolean reachedEmbedding = entered.await(20, TimeUnit.SECONDS);
    check("race_reingest_reached_inflight_embedding", reachedEmbedding);
    HttpResult deleteDuringReingest =
        call("DELETE", "/knowledge/files/" + docRace, U_OWNER, null, null);
    Map<String, Object> afterDeleteDuringRace = snapshot(docRace, KB_PRIVATE);
    release.countDown();
    HttpResult reingestResult = reingestFuture.get(30, TimeUnit.SECONDS);
    pool.shutdownNow();
    Map<String, Object> afterRace = snapshot(docRace, KB_PRIVATE);
    details.put(
        "in_flight_race",
        Map.of(
            "documentId", docRace,
            "delete_response", deleteDuringReingest.rawJson,
            "after_delete_during_reingest", afterDeleteDuringRace,
            "reingest_response", reingestResult.rawJson,
            "after_reingest_finished", afterRace));
    check(
        "race_delete_during_reingest_success",
        deleteDuringReingest.code == 1 && deleteDuringReingest.data.asBoolean());
    check(
        "race_metadata_stays_deleted_after_reingest",
        Integer.valueOf(1).equals(((Number) fileRow(docRace).get("is_deleted")).intValue()));
    check(
        "race_vector_reinserted_by_inflight_upsert_observed",
        ((Number) afterRace.get("vectorCount")).intValue() > 0);
    check(
        "race_detail_hidden_after_reingest",
        nullOrMissing(call("GET", "/knowledge/files/" + docRace, U_OWNER, null, null)));
    check("race_list_excludes_after_reingest", !listContains(U_OWNER, KB_PRIVATE, docRace));
    check("race_sparse_recall_hidden_after_reingest", noSparseCandidateContains(U_OWNER, marker));
    check(
        "race_vector_recall_hidden_after_reingest",
        !vectorRecallDocumentIds(marker).contains(docRace));
    HttpResult retryAfterRace = call("DELETE", "/knowledge/files/" + docRace, U_OWNER, null, null);
    Map<String, Object> afterRetry = snapshot(docRace, KB_PRIVATE);
    details.put(
        "race_retry_cleanup", Map.of("response", retryAfterRace.rawJson, "after", afterRetry));
    check(
        "race_retry_cleans_reinserted_vectors_only",
        retryAfterRace.code == 1
            && Integer.valueOf(0).equals(afterRetry.get("vectorCount"))
            && Integer.valueOf(0).equals(afterRetry.get("chunkCount")));
    check(
        "race_retry_metadata_stays_deleted",
        Integer.valueOf(1).equals(((Number) fileRow(docRace).get("is_deleted")).intValue()));
    HttpResult reingestAfterDelete =
        call("POST", "/knowledge/files/" + docRace + "/reingest", U_OWNER, null, null);
    check(
        "post_delete_reingest_rejected_not_recreated",
        reingestAfterDelete.code != 1
            && Integer.valueOf(0).equals(snapshot(docRace, KB_PRIVATE).get("chunkCount"))
            && Integer.valueOf(0).equals(snapshot(docRace, KB_PRIVATE).get("vectorCount")));
    details.put("post_delete_reingest_response", reingestAfterDelete.rawJson);
  }

  private void runDeletedKnowledgeBaseBoundary(String docMain) throws Exception {
    String docKeep =
        jdbc.queryForObject(
            "SELECT document_id FROM uploaded_file WHERE document_id <> ? AND knowledge_base = ? AND is_deleted = 0 ORDER BY id DESC LIMIT 1",
            String.class,
            docMain,
            String.valueOf(KB_PRIVATE));
    Map<String, Object> before = snapshot(docKeep, KB_PRIVATE);
    jdbc.update("UPDATE knowledge_base SET is_deleted = 1 WHERE id = ?", KB_PRIVATE);
    HttpResult get = call("GET", "/knowledge/files/" + docKeep, U_OWNER, null, null);
    HttpResult delete = call("DELETE", "/knowledge/files/" + docKeep, U_OWNER, null, null);
    Map<String, Object> after = snapshot(docKeep, KB_PRIVATE);
    details.put(
        "deleted_kb_residual_file",
        Map.of(
            "documentId",
            docKeep,
            "before",
            before,
            "get",
            get.rawJson,
            "delete",
            delete.rawJson,
            "after",
            after));
    check("deleted_kb_residual_file_GET_denied12002", get.code == 12002);
    check("deleted_kb_residual_file_DELETE_denied12002", delete.code == 12002);
    check("deleted_kb_residual_file_deny_no_side_effect", before.equals(after));
  }

  private Map<String, Object> adjacentScopeEvidence() {
    Map<String, Object> adjacent = new LinkedHashMap<>();
    adjacent.put(
        "strategy_endpoints_untouched",
        Map.of(
            "paths",
            List.of(
                "GET /knowledge/strategies",
                "PUT /knowledge/strategies/{key}",
                "DELETE /knowledge/strategies/{key}",
                "POST /knowledge/strategies/{key}/rollback"),
            "note",
            "相邻策略端点仅挂 900、KbAdminRetrievalStrategyWriteService 不按目标库 canRead/canWrite 复核；本轮未修改，未触发写操作，单列静态证据 KnowledgeAdminController.java:123-156"));
    adjacent.put(
        "full_sync_endpoints_untouched",
        Map.of(
            "paths",
            List.of("POST /knowledge/admin/sync/{entity}", "POST /knowledge/admin/sync/all"),
            "note",
            "仍仅挂 900、无库级范围；高成本/高影响，本轮未触发，仅静态列证：KnowledgeAdminController.java:209-246"));
    return adjacent;
  }

  private boolean nullOrMissing(HttpResult result) {
    return result.code == 1 && (result.data.isNull() || result.data.isMissingNode());
  }

  private Map<String, Object> snapshot(String docId, long kbId) throws Exception {
    Map<String, Object> file = fileRow(docId);
    List<Map<String, Object>> chunks =
        jdbc.queryForList(
            "SELECT id, chunk_index, chunk_text, is_deleted, chunk_role FROM document_vector_chunk WHERE document_id = ? ORDER BY id",
            docId);
    List<Map<String, Object>> hits = vectorHits(docId, kbId);
    Map<String, Object> snap = new LinkedHashMap<>();
    snap.put("file", file);
    snap.put("chunkCount", chunks.size());
    snap.put("chunksFingerprint", mapper.writeValueAsString(chunks));
    snap.put("vectorCount", hits.size());
    snap.put("vectorsFingerprint", mapper.writeValueAsString(hits));
    return snap;
  }

  private Map<String, Object> fileRow(String docId) {
    List<Map<String, Object>> rows =
        jdbc.queryForList(
            "SELECT id, is_deleted, status, segment_count, vector_count, knowledge_base, deleted_by, update_time FROM uploaded_file WHERE document_id = ?",
            docId);
    Map<String, Object> result = new LinkedHashMap<>();
    if (rows.isEmpty()) {
      result.put("exists", false);
    } else {
      result.putAll(rows.get(0));
      result.put("exists", true);
    }
    return result;
  }

  private List<Map<String, Object>> vectorHits(String docId, long kbId) {
    List<VectorSearchHit> hits =
        vectorStore.search(
            new VectorSearchRequest(
                queryVector(),
                1000,
                0.0,
                Map.of("knowledgeBaseId", List.of(String.valueOf(kbId)))));
    List<Map<String, Object>> result = new ArrayList<>();
    for (VectorSearchHit hit : hits) {
      if (docId.equals(hit.documentId())) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("chunkId", hit.chunkId());
        row.put("documentId", hit.documentId());
        row.put("text", hit.text());
        result.add(row);
      }
    }
    result.sort(
        (left, right) ->
            String.valueOf(left.get("chunkId")).compareTo(String.valueOf(right.get("chunkId"))));
    return result;
  }

  private boolean listContains(long userId, long kbId, String docId) throws Exception {
    HttpResult result =
        call(
            "GET", "/knowledge/files?kbId=" + kbId + "&pageNum=1&pageSize=100", userId, null, null);
    if (result.code != 1) {
      return false;
    }
    for (JsonNode item : result.data) {
      if (docId.equals(item.path("documentId").asText())) {
        return true;
      }
    }
    return false;
  }

  private boolean noSparseCandidateContains(long userId, String marker) throws Exception {
    String body =
        mapper.writeValueAsString(
            Map.of("query", marker, "kbId", KB_PRIVATE, "topK", 10, "useVector", false));
    HttpResult result = call("POST", "/knowledge/retrieval/test", userId, body, "application/json");
    if (result.code != 1) {
      return false;
    }
    for (JsonNode candidate : result.data.path("candidates")) {
      if (candidate.path("text").asText("").contains(marker)) {
        return false;
      }
    }
    return true;
  }

  private List<String> vectorRecallDocumentIds(String marker) {
    UserContext user =
        new UserContext(U_OWNER, ROLE_900, 1L, DataScopeLevel.NONE, "kbdel-recall-" + U_OWNER);
    return UserContextHolder.callWith(
        user,
        () -> {
          KnowledgeRetrievalPort.RetrievalResult result =
              retrievalService.retrieve(
                  new KnowledgeRetrievalPort.RetrievalQuery(
                      marker, U_OWNER, List.of(String.valueOf(KB_PRIVATE)), 10, null, null));
          return result.sources().stream().map(SourceReference::documentId).toList();
        });
  }

  private float[] queryVector() {
    float[] vector = new float[1024];
    vector[0] = 1.0f;
    return vector;
  }

  private HttpResult call(String method, String path, Long userId, String body, String contentType)
      throws Exception {
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(Duration.ofSeconds(40));
    if (userId != null) {
      builder.header("token", RoleTokenSupport.tokenOfUserId(userId));
    }
    if (body != null) {
      builder.header("Content-Type", contentType == null ? "application/json" : contentType);
      builder.method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
    } else if ("DELETE".equals(method)) {
      builder.DELETE();
    } else if ("POST".equals(method)) {
      builder.POST(HttpRequest.BodyPublishers.noBody());
    } else {
      builder.GET();
    }
    HttpResponse<String> response =
        http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    JsonNode root =
        response.body() == null || response.body().isBlank()
            ? mapper.createObjectNode()
            : mapper.readTree(response.body());
    return new HttpResult(
        response.statusCode(), root.path("code").asInt(-1), root.path("data"), response.body());
  }

  private String tokenOf(long userId) {
    return RoleTokenSupport.tokenOfUserId(userId);
  }

  private void check(String name, boolean value) {
    checks.put(name, value);
    if (!value) {
      checkFailures.add(name);
    }
  }

  private void writeEvidence() throws IOException {
    Map<String, Object> evidence = new LinkedHashMap<>();
    evidence.put("head", System.getProperty("kbdel.head", "unrecorded"));
    evidence.put("checks", checks);
    evidence.put("check_count", checks.size());
    evidence.put("check_failures", checkFailures);
    evidence.put("all_checks_true", checkFailures.isEmpty());
    evidence.put("details", details);
    evidence.put("stub_calls", STUB.callsSnapshot());
    Path out = evidenceDir.resolve("kb_file_auth_delete_acceptance.json");
    Files.writeString(out, mapper.writeValueAsString(evidence), StandardCharsets.UTF_8);
  }

  private record HttpResult(int httpStatus, int code, JsonNode data, String rawJson) {}

  /** 只监听 127.0.0.1 的 DashScope 原生 embedding 替身；可阻塞下一次请求以构造在途重建竞态。 */
  static final class EmbeddingStub {
    private final ObjectMapper mapper = new ObjectMapper();
    private final List<Map<String, Object>> calls = Collections.synchronizedList(new ArrayList<>());
    private final AtomicInteger seq = new AtomicInteger();
    private final AtomicBoolean blockNext = new AtomicBoolean(false);
    private volatile CountDownLatch entered;
    private volatile CountDownLatch release;
    private HttpServer server;
    private ExecutorService executor;

    synchronized void start() {
      if (server != null) {
        return;
      }
      try {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      } catch (IOException exception) {
        throw new IllegalStateException("启动回环 embedding 替身失败", exception);
      }
      executor = Executors.newCachedThreadPool();
      server.setExecutor(executor);
      server.createContext("/", this::handle);
      server.start();
    }

    String baseUrl() {
      return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    void armBlockNextEmbedding(CountDownLatch enteredLatch, CountDownLatch releaseLatch) {
      entered = enteredLatch;
      release = releaseLatch;
      blockNext.set(true);
    }

    List<Map<String, Object>> callsSnapshot() {
      synchronized (calls) {
        return new ArrayList<>(calls);
      }
    }

    private void handle(HttpExchange exchange) throws IOException {
      String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
      String path = exchange.getRequestURI().getPath();
      boolean expected = path.endsWith("/api/v1/services/embeddings/text-embedding/text-embedding");
      Map<String, Object> record = new LinkedHashMap<>();
      record.put("seq", seq.incrementAndGet());
      record.put("method", exchange.getRequestMethod());
      record.put("path", path);
      record.put("host", String.valueOf(exchange.getRequestHeaders().getFirst("Host")));
      record.put("remoteAddress", exchange.getRemoteAddress().getAddress().getHostAddress());
      record.put("expected", expected);
      record.put("bodyBytes", body.getBytes(StandardCharsets.UTF_8).length);
      try {
        JsonNode request = mapper.readTree(body);
        record.put("model", request.path("model").asText(""));
        record.put("inputCount", request.path("input").path("texts").size());
        record.put(
            "inputSample",
            request
                .path("input")
                .path("texts")
                .path(0)
                .asText("")
                .substring(
                    0,
                    Math.min(80, request.path("input").path("texts").path(0).asText("").length())));
      } catch (Exception ignored) {
        record.put("bodySample", body.substring(0, Math.min(120, body.length())));
      }
      calls.add(record);
      if (expected && blockNext.compareAndSet(true, false)) {
        CountDownLatch enteredLatch = entered;
        CountDownLatch releaseLatch = release;
        if (enteredLatch != null) {
          enteredLatch.countDown();
        }
        if (releaseLatch != null) {
          try {
            releaseLatch.await(30, TimeUnit.SECONDS);
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          }
        }
      }
      String responseBody;
      int status;
      if (expected) {
        StringBuilder vector = new StringBuilder();
        for (int i = 0; i < 1024; i++) {
          if (i > 0) {
            vector.append(',');
          }
          vector.append(i == 0 ? "1.0" : "0.0");
        }
        responseBody =
            "{\"request_id\":\"stub-"
                + seq.get()
                + "\",\"output\":{\"embeddings\":[{\"text_index\":0,\"embedding\":["
                + vector
                + "]}]},\"usage\":{\"total_tokens\":8}}";
        status = 200;
      } else {
        responseBody =
            "{\"code\":\"UnexpectedPath\",\"message\":\"loopback stub only serves native embedding path\"}";
        status = 404;
      }
      byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().set("Content-Type", "application/json");
      exchange.sendResponseHeaders(status, bytes.length);
      try (var out = exchange.getResponseBody()) {
        out.write(bytes);
      }
    }

    synchronized void close() {
      if (server != null) {
        server.stop(0);
        server = null;
      }
      if (executor != null) {
        executor.shutdownNow();
        executor = null;
      }
    }
  }
}
