package dev.manish.dishpatch.shared.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.shared.validation.Phone;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

@WebMvcTest(ValidationProblemsTest.OrdersController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import({ValidationProblemsTest.OrdersController.class, GlobalExceptionHandler.class})
class ValidationProblemsTest {

  @Autowired private MockMvc mvc;

  record Line(@NotBlank @Size(max = 80) String name, @Min(1) int quantity) {}

  record Customer(@NotBlank String name, @Phone String phone) {}

  record OrderRequest(
      @Valid Customer customer,
      @NotEmpty List<@Valid Line> lines,
      @Digits(integer = 6, fraction = 2) BigDecimal tip) {}

  @RestController
  static class OrdersController {

    @PostMapping(value = "/orders", consumes = MediaType.APPLICATION_JSON_VALUE)
    String create(@Valid @RequestBody OrderRequest order) {
      return "created";
    }

    @GetMapping("/menus/{slug}")
    String menu(@PathVariable @Pattern(regexp = "[a-z0-9-]{1,40}") String slug) {
      return slug;
    }

    @PostMapping(value = "/menus/{slug}/orders", consumes = MediaType.APPLICATION_JSON_VALUE)
    String createForMenu(
        @PathVariable @Pattern(regexp = "[a-z0-9-]{1,40}") String slug,
        @Valid @RequestBody OrderRequest order) {
      return slug;
    }

    @GetMapping("/orders")
    String list(@RequestParam @Min(1) @Max(100) int limit) {
      return Integer.toString(limit);
    }

    @GetMapping("/receipts")
    String receipts(@RequestParam("page_size") @Max(100) int pageSize) {
      return Integer.toString(pageSize);
    }

    @GetMapping("/broken")
    @NotBlank String broken() {
      return "";
    }
  }

  @Test
  void invalidNestedObjectAndList_listEveryFieldWithCodeAndMessage() throws Exception {
    String body =
        """
        {"customer": {"name": " ", "phone": "555-0100"},
         "lines": [{"name": "Tea", "quantity": 1}, {"name": "", "quantity": 0}],
         "tip": "1.234"}
        """;

    mvc.perform(post("/orders").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentType("application/problem+json"))
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.type").value("/problems/validation-failed"))
        .andExpect(jsonPath("$.errors", hasSize(5)))
        .andExpect(
            jsonPath("$.errors[*].field")
                .value(
                    containsInAnyOrder(
                        "customer.name",
                        "customer.phone",
                        "lines[1].name",
                        "lines[1].quantity",
                        "tip")))
        .andExpect(
            jsonPath("$.errors[*].code")
                .value(containsInAnyOrder("NotBlank", "Phone", "NotBlank", "Min", "Digits")))
        .andExpect(jsonPath("$.errors[?(@.field == 'lines[1].quantity')].message").isNotEmpty());
  }

  @Test
  void emptyList_isReportedOnTheListField() throws Exception {
    mvc.perform(
            post("/orders")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"customer\": {\"name\": \"Ann\"}, \"lines\": []}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value("lines"))
        .andExpect(jsonPath("$.errors[0].code").value("NotEmpty"));
  }

  @Test
  void invalidPathVariable_isListedByParameterName() throws Exception {
    mvc.perform(get("/menus/Not_A_Slug"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.errors[0].field").value("slug"))
        .andExpect(jsonPath("$.errors[0].code").value("Pattern"));
  }

  @Test
  void invalidQueryParameter_isListedByParameterName() throws Exception {
    mvc.perform(get("/orders").param("limit", "500"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value("limit"))
        .andExpect(jsonPath("$.errors[0].code").value("Max"));
  }

  @Test
  void problemBody_hasOnlyTheMembersTheOpenApiProblemSchemaDocuments() throws Exception {
    String body =
        mvc.perform(get("/orders").param("limit", "500"))
            .andExpect(status().isBadRequest())
            .andReturn()
            .getResponse()
            .getContentAsString();
    JsonMapper strict =
        JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

    ProblemSchema problem = strict.readValue(body, ProblemSchema.class);

    assertThat(problem.code()).isEqualTo("VALIDATION_FAILED");
    assertThat(problem.errors())
        .extracting(GlobalExceptionHandler.InvalidValue::field)
        .containsExactly("limit");
  }

  @Test
  void invalidRenamedQueryParameter_isListedByTheNameTheClientSent() throws Exception {
    mvc.perform(get("/receipts").param("page_size", "500"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value("page_size"))
        .andExpect(jsonPath("$.errors[0].code").value("Max"));
  }

  @Test
  void invalidReturnValue_isServerError() throws Exception {
    mvc.perform(get("/broken"))
        .andExpect(status().isInternalServerError())
        .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
        .andExpect(jsonPath("$.errors").doesNotExist());
  }

  @Test
  void invalidBodyCheckedWithConstrainedParameter_listsBodyFieldsAndParameter() throws Exception {
    String body =
        """
        {"customer": {"name": "Ann"}, "lines": [{"name": "Tea", "quantity": 0}]}
        """;

    mvc.perform(
            post("/menus/Bad_Slug/orders").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(
            jsonPath("$.errors[*].field").value(containsInAnyOrder("slug", "lines[0].quantity")))
        .andExpect(jsonPath("$.errors[*].code").value(containsInAnyOrder("Pattern", "Min")));
  }

  @Test
  void validRequest_passes() throws Exception {
    String body =
        """
        {"customer": {"name": "Ann", "phone": "+14155550100"},
         "lines": [{"name": "Tea", "quantity": 2}], "tip": "1.50"}
        """;

    mvc.perform(post("/orders").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isOk());
  }
}
