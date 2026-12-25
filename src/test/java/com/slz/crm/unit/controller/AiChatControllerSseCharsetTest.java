package com.slz.crm.unit.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.slz.crm.platform.contract.AssistantChatRequest;
import com.slz.crm.platform.contract.SourceReference;
import com.slz.crm.server.ai.AiChatResume;
import com.slz.crm.server.ai.AiChatSseEventWriter;
import com.slz.crm.server.ai.AiStreamRegistry;
import com.slz.crm.server.controller.AiChatController;
import com.slz.crm.server.properties.AiProperties;
import com.slz.crm.server.service.AiChatService;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** `/ai/chat/stream` 的实际 Spring MVC 写出必须保留中文，并以 UTF-8 重放同一 payload。 */
@ExtendWith(MockitoExtension.class)
@DisplayName("AI 流式响应的 UTF-8 正文、来源摘要与 Last-Event-ID 重放")
class AiChatControllerSseCharsetTest {

  private static final String GENERATION = "gen-chinese-resume";
  private static final SourceReference SOURCE =
      new SourceReference(
          "md", "hybrid", "规则.md", "doc-1", "chunk-1", 0, 1, null, "来源摘要中文：保留原规则与正反例", 0.91D);

  @Mock private AiChatService aiChatService;

  private final AiChatSseEventWriter writer = new AiChatSseEventWriter();
  private MockMvc mockMvc;

  @BeforeEach
  void setUp() {
    AiChatController controller = new AiChatController();
    ReflectionTestUtils.setField(controller, "aiChatService", aiChatService);
    ReflectionTestUtils.setField(controller, "aiProperties", new AiProperties());
    mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
  }

  @Test
  void streamChatWritesChineseDeltaAndSourcesAsUtf8() throws Exception {
    doAnswer(
            invocation -> {
              SseEmitter emitter = invocation.getArgument(1);
              writer.sendEvent(emitter, "delta", writer.toDeltaJson("中文正文：重复转化只返回原编号"));
              writer.sendEvent(emitter, "sources", writer.toSourcesJson(List.of(SOURCE)));
              emitter.complete();
              return null;
            })
        .when(aiChatService)
        .streamChat(
            any(AssistantChatRequest.class), any(SseEmitter.class), nullable(AiChatResume.class));

    MvcResult result =
        mockMvc
            .perform(
                post("/ai/chat/stream")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"message\":\"测试中文流\",\"useKnowledgeBase\":true}"))
            .andExpect(request().asyncStarted())
            .andReturn();
    MvcResult dispatched =
        mockMvc.perform(asyncDispatch(result)).andExpect(status().isOk()).andReturn();
    byte[] bytes = dispatched.getResponse().getContentAsByteArray();
    String raw = new String(bytes, StandardCharsets.UTF_8);

    assertThat(dispatched.getResponse().getContentType())
        .contains("text/event-stream")
        .containsIgnoringCase("charset=UTF-8");
    assertThat(raw).contains("中文正文：重复转化只返回原编号");
    assertThat(raw).contains("来源摘要中文：保留原规则与正反例");
    assertThat(new String(bytes, StandardCharsets.ISO_8859_1)).doesNotContain("??");
  }

  @Test
  void lastEventIdReplaysBufferedChinesePayloadOverUtf8Http() throws Exception {
    AtomicReference<AiStreamRegistry.ActiveStream> activeRef = new AtomicReference<>();
    doAnswer(
            invocation -> {
              SseEmitter emitter = invocation.getArgument(1);
              AiChatResume resume = invocation.getArgument(2);
              if (resume == null) {
                AiStreamRegistry.ActiveStream active =
                    new AiStreamRegistry.ActiveStream(77L, emitter, GENERATION);
                active.setAssistantMessageId(12L);
                activeRef.set(active);
                writer.sendBufferedEvent(
                    active, "start", writer.toStartJson("77", 12L, GENERATION));
                writer.sendBufferedEvent(active, "sources", writer.toSourcesJson(List.of(SOURCE)));
                writer.sendBufferedEvent(active, "delta", writer.toDeltaJson("断线前的开头中文"));
              } else {
                AiStreamRegistry.ActiveStream active = activeRef.get();
                boolean resumed = writer.resume(active, emitter, resume.lastEventId());
                if (resumed) {
                  writer.sendBufferedEvent(active, "delta", writer.toDeltaJson("续传后的结尾中文"));
                }
                emitter.complete();
              }
              return null;
            })
        .when(aiChatService)
        .streamChat(
            any(AssistantChatRequest.class), any(SseEmitter.class), nullable(AiChatResume.class));

    MvcResult first =
        mockMvc
            .perform(
                post("/ai/chat/stream")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"message\":\"先断开再续传\"}"))
            .andExpect(request().asyncStarted())
            .andReturn();
    assertThat(first.getResponse().getStatus()).isEqualTo(200);
    String lastSeenId = GENERATION + ":1";
    MvcResult secondResult =
        mockMvc
            .perform(
                post("/ai/chat/stream")
                    .header("Last-Event-ID", lastSeenId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"message\":\"续传同一生成\"}"))
            .andExpect(request().asyncStarted())
            .andReturn();
    MvcResult second =
        mockMvc.perform(asyncDispatch(secondResult)).andExpect(status().isOk()).andReturn();
    String raw = new String(second.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);

    assertThat(raw).doesNotContain("event:start");
    assertThat(raw).contains("来源摘要中文：保留原规则与正反例");
    assertThat(raw).contains("断线前的开头中文");
    assertThat(raw).contains("续传后的结尾中文");
    assertThat(raw).contains(GENERATION + ":2").contains(GENERATION + ":4");
    assertThat(raw).doesNotContain("??");
    ArgumentCaptor<AiChatResume> resumeArguments = ArgumentCaptor.forClass(AiChatResume.class);
    verify(aiChatService, org.mockito.Mockito.times(2))
        .streamChat(
            any(AssistantChatRequest.class), any(SseEmitter.class), resumeArguments.capture());
    assertThat(resumeArguments.getAllValues().get(1))
        .isEqualTo(new AiChatResume(GENERATION, lastSeenId));
  }
}
