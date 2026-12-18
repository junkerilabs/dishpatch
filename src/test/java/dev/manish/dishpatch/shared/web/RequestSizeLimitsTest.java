package dev.manish.dishpatch.shared.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@WebMvcTest(RequestSizeLimitsTest.NotesController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import({RequestSizeLimitsTest.NotesController.class, GlobalExceptionHandler.class})
class RequestSizeLimitsTest {

  /** The default of {@code JSON_MAX_DOCUMENT_LENGTH} in application.yml. */
  private static final int JSON_LIMIT = 102_400;

  @Autowired private MockMvc mvc;

  @Autowired private NotesController controller;

  record Note(String text) {}

  @RestController
  static class NotesController {

    final AtomicReference<byte[]> lastWebhook = new AtomicReference<>();

    @PostMapping(value = "/notes", consumes = MediaType.APPLICATION_JSON_VALUE)
    String create(@RequestBody Note note) {
      return Integer.toString(note.text().length());
    }

    @PostMapping(value = "/documents", consumes = MediaType.APPLICATION_JSON_VALUE)
    String document(@RequestBody Map<String, Object> document) {
      return Integer.toString(document.size());
    }

    @PostMapping(value = "/webhooks/test", consumes = MediaType.ALL_VALUE)
    String webhook(@RequestBody byte[] payload) {
      lastWebhook.set(payload);
      return Integer.toString(payload.length);
    }
  }

  private static String noteOfLength(int bodyLength) {
    String prefix = "{\"text\":\"";
    String suffix = "\"}";
    return prefix + "a".repeat(bodyLength - prefix.length() - suffix.length()) + suffix;
  }

  @Test
  void jsonBodyAtTheLimit_isAccepted() throws Exception {
    mvc.perform(
            post("/notes")
                .contentType(MediaType.APPLICATION_JSON)
                .content(noteOfLength(JSON_LIMIT)))
        .andExpect(status().isOk());
  }

  @Test
  void jsonBodyOverTheLimit_isPayloadTooLarge() throws Exception {
    mvc.perform(
            post("/notes")
                .contentType(MediaType.APPLICATION_JSON)
                .content(noteOfLength(JSON_LIMIT + 1024)))
        .andExpect(status().isContentTooLarge())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"))
        .andExpect(jsonPath("$.status").value(413))
        .andExpect(jsonPath("$.type").value("/problems/payload-too-large"));
  }

  @Test
  void malformedJsonUnderTheLimit_staysBadRequest() throws Exception {
    mvc.perform(post("/notes").contentType(MediaType.APPLICATION_JSON).content("{\"text\":"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
  }

  @Test
  void jsonNestedTooDeepUnderTheLength_staysBadRequest() throws Exception {
    int depth = 2_000;
    String body = "{\"a\":".repeat(depth) + "1" + "}".repeat(depth);

    mvc.perform(post("/documents").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
  }

  @Test
  void webhookBody_reachesTheControllerByteForByte() throws Exception {
    byte[] payload =
        "{ \"id\": \"evt_1\",\n  \"amount\": 12.50 }\r\n".getBytes(StandardCharsets.UTF_8);

    mvc.perform(post("/webhooks/test").contentType(MediaType.APPLICATION_JSON).content(payload))
        .andExpect(status().isOk());

    assertThat(controller.lastWebhook.get()).isEqualTo(payload);
  }

  @Test
  void webhookBody_isNotLimitedByTheJsonLimit() throws Exception {
    byte[] payload = noteOfLength(JSON_LIMIT + 1024).getBytes(StandardCharsets.UTF_8);

    mvc.perform(post("/webhooks/test").contentType(MediaType.APPLICATION_JSON).content(payload))
        .andExpect(status().isOk());

    assertThat(controller.lastWebhook.get()).isEqualTo(payload);
  }
}
