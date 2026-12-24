package dev.manish.dishpatch.shared.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.logging.LogFields;
import java.util.List;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@WebMvcTest(GlobalExceptionHandlerTest.FailingController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import({GlobalExceptionHandlerTest.FailingController.class, GlobalExceptionHandler.class})
class GlobalExceptionHandlerTest {

  private static final String PROBLEM_JSON = "application/problem+json";

  @Autowired private MockMvc mvc;

  /** A module's codes, as a module would declare them. */
  enum MenuErrorCode implements ErrorCode {
    MENU_ITEM_NOT_FOUND(HttpStatus.NOT_FOUND, "Menu item not found"),
    MENU_LOCKED(HttpStatus.CONFLICT, "Menu is locked");

    private final HttpStatus status;
    private final String title;

    MenuErrorCode(HttpStatus status, String title) {
      this.status = status;
      this.title = title;
    }

    @Override
    public HttpStatus status() {
      return status;
    }

    @Override
    public String title() {
      return title;
    }
  }

  record Item(String name, List<Extra> extras) {}

  record Extra(Size size) {}

  enum Size {
    SMALL,
    LARGE
  }

  @RestController
  static class FailingController {

    @GetMapping("/items/missing")
    String missing() {
      throw new DomainException(MenuErrorCode.MENU_ITEM_NOT_FOUND, "No menu item has that id.");
    }

    @GetMapping("/items/locked")
    String locked() {
      throw new DomainException(MenuErrorCode.MENU_LOCKED, "The menu is being published.");
    }

    @GetMapping("/items/broken")
    String broken() {
      throw new IllegalStateException("secret internal detail");
    }

    @GetMapping("/items/stale")
    String stale() {
      throw new ObjectOptimisticLockingFailureException("Item", "42");
    }

    @GetMapping("/items/count")
    String count(@RequestParam int limit) {
      return Integer.toString(limit);
    }

    @PostMapping(value = "/items", consumes = MediaType.APPLICATION_JSON_VALUE)
    String create(@RequestBody Item item) {
      return item.name();
    }
  }

  @BeforeEach
  void setRequestId() {
    MDC.put(LogFields.REQUEST_ID, "req-123");
  }

  @AfterEach
  void clearRequestId() {
    MDC.clear();
  }

  @Test
  void domainException_returnsItsCodeTitleTypeAndDetail() throws Exception {
    mvc.perform(get("/items/missing"))
        .andExpect(status().isNotFound())
        .andExpect(content().contentType(PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value("/problems/menu-item-not-found"))
        .andExpect(jsonPath("$.title").value("Menu item not found"))
        .andExpect(jsonPath("$.status").value(404))
        .andExpect(jsonPath("$.detail").value("No menu item has that id."))
        .andExpect(jsonPath("$.instance").value("/items/missing"))
        .andExpect(jsonPath("$.code").value("MENU_ITEM_NOT_FOUND"))
        .andExpect(jsonPath("$.requestId").value("req-123"));
  }

  @Test
  void domainException_conflict_keepsItsStatus() throws Exception {
    mvc.perform(get("/items/locked"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("MENU_LOCKED"));
  }

  @Test
  void optimisticLockFailure_returns409StaleVersion() throws Exception {
    mvc.perform(get("/items/stale"))
        .andExpect(status().isConflict())
        .andExpect(content().contentType(PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("STALE_VERSION"))
        .andExpect(jsonPath("$.type").value("/problems/stale-version"));
  }

  @Test
  void unexpectedException_returnsGeneric500WithRequestIdOnly() throws Exception {
    mvc.perform(get("/items/broken"))
        .andExpect(status().isInternalServerError())
        .andExpect(content().contentType(PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
        .andExpect(jsonPath("$.type").value("/problems/internal-error"))
        .andExpect(jsonPath("$.requestId").value("req-123"))
        .andExpect(content().string(Matchers.not(Matchers.containsString("secret"))))
        .andExpect(content().string(Matchers.not(Matchers.containsString("IllegalState"))));
  }

  @Test
  void unknownRoute_returns404Problem() throws Exception {
    mvc.perform(get("/nothing-here"))
        .andExpect(status().isNotFound())
        .andExpect(content().contentType(PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.type").value("/problems/not-found"))
        .andExpect(jsonPath("$.title").value("Resource not found"));
  }

  @Test
  void unsupportedMethod_returns405Problem() throws Exception {
    mvc.perform(post("/items/missing"))
        .andExpect(status().isMethodNotAllowed())
        .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));
  }

  @Test
  void unsupportedContentType_returns415Problem() throws Exception {
    mvc.perform(post("/items").contentType(MediaType.TEXT_PLAIN).content("x"))
        .andExpect(status().isUnsupportedMediaType())
        .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
  }

  @Test
  void malformedBody_returns400Problem() throws Exception {
    mvc.perform(post("/items").contentType(MediaType.APPLICATION_JSON).content("{not json"))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentType(PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
  }

  @Test
  void bodyValueThatDoesNotFit_isNamed() throws Exception {
    create("{\"name\": \"Momo\", \"extras\": [{\"size\": \"SMALL\"}, {\"size\": \"HUGE\"}]}")
        .andExpect(jsonPath("$.errors[0].field").value("extras[1].size"))
        .andExpect(jsonPath("$.errors[0].message").value("must be one of SMALL, LARGE"));
    create("{\"name\": \"Momo\", \"extras\": \"none\"}")
        .andExpect(jsonPath("$.errors[0].field").value("extras"))
        .andExpect(jsonPath("$.errors[0].message").value("is not a value this field takes"));
  }

  private ResultActions create(String body) throws Exception {
    return mvc.perform(post("/items").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
  }

  @Test
  void missingOrUnconvertibleParameter_returns400Problem() throws Exception {
    mvc.perform(get("/items/count"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    mvc.perform(get("/items/count").param("limit", "many"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
  }
}
