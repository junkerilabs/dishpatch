package dev.manish.dishpatch.shared.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.shared.validation.KeepWhitespace;
import dev.manish.dishpatch.shared.validation.MoneyAmount;
import dev.manish.dishpatch.shared.validation.PhoneNumber;
import dev.manish.dishpatch.shared.validation.RangeBounds;
import dev.manish.dishpatch.shared.validation.RequestInputConfiguration;
import dev.manish.dishpatch.shared.validation.Slug;
import dev.manish.dishpatch.shared.validation.TimeRange;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.List;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@WebMvcTest(
    controllers = ValidationProblemsTest.ProbeController.class,
    excludeAutoConfiguration = UserDetailsServiceAutoConfiguration.class)
@AutoConfigureMockMvc(addFilters = false)
@Import({ValidationProblemsTest.ProbeController.class, RequestInputConfiguration.class})
class ValidationProblemsTest {

  private static final String VALID_ITEM =
      """
      {"name": "  <b>Tom & Jerry</b> special  ", "slug": "tom-and-jerry", "price": 12.50,
       "phone": "+15551234567", "secretPhrase": "  two spaces  ",
       "options": [{"label": "Large", "priceDelta": -1.00}],
       "hours": {"start": "11:00", "end": "22:00"}}
      """;

  @Autowired private MockMvc mockMvc;

  @Test
  void validBody_isAcceptedWithStringsTrimmedAndFreeTextKeptAsSent() throws Exception {
    mockMvc
        .perform(post("/probe/items").contentType(MediaType.APPLICATION_JSON).content(VALID_ITEM))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.name").value("<b>Tom & Jerry</b> special"))
        .andExpect(jsonPath("$.secretPhrase").value("  two spaces  "))
        .andExpect(jsonPath("$.price").value(12.50));
  }

  @Test
  void invalidBody_listsEveryNestedAndListFieldInOrder() throws Exception {
    String body =
        """
        {"name": "   ", "slug": "Tom_And_Jerry", "price": 12.505, "phone": "555-1234",
         "options": [{"label": "Large", "priceDelta": 1}, {"label": "", "priceDelta": 0}],
         "hours": {"start": "22:00", "end": "11:00"}}
        """;
    mockMvc
        .perform(post("/probe/items").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.title").value("Request validation failed"))
        .andExpect(jsonPath("$.detail").value(GlobalExceptionHandler.VALIDATION_DETAIL))
        .andExpect(jsonPath("$.instance").value("/probe/items"))
        .andExpect(jsonPath("$.errors.length()").value(6))
        .andExpect(jsonPath("$.errors[0].field").value("hours.end"))
        .andExpect(jsonPath("$.errors[0].code").value("TimeRange"))
        .andExpect(jsonPath("$.errors[0].message").value("must be after the start"))
        .andExpect(jsonPath("$.errors[1].field").value("name"))
        .andExpect(jsonPath("$.errors[1].code").value("NotBlank"))
        .andExpect(jsonPath("$.errors[2].field").value("options[1].label"))
        .andExpect(jsonPath("$.errors[2].code").value("NotBlank"))
        .andExpect(jsonPath("$.errors[3].field").value("phone"))
        .andExpect(jsonPath("$.errors[3].code").value("PhoneNumber"))
        .andExpect(jsonPath("$.errors[4].field").value("price"))
        .andExpect(jsonPath("$.errors[4].code").value("MoneyAmount"))
        .andExpect(jsonPath("$.errors[5].field").value("slug"))
        .andExpect(jsonPath("$.errors[5].code").value("Slug"));
  }

  @Test
  void invalidBody_neverRepeatsTheRejectedValue() throws Exception {
    String body =
        """
        {"name": "ok", "slug": "ok", "price": 1, "phone": "secret-phone-555",
         "options": [{"label": "Large"}]}
        """;
    mockMvc
        .perform(post("/probe/items").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isBadRequest())
        .andExpect(content().string(Matchers.not(Matchers.containsString("secret-phone-555"))));
  }

  @Test
  void emptyList_isReportedOnTheListField() throws Exception {
    String body =
        """
        {"name": "ok", "slug": "ok", "price": 1, "options": []}
        """;
    mockMvc
        .perform(post("/probe/items").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value("options"))
        .andExpect(jsonPath("$.errors[0].code").value("NotEmpty"));
  }

  @Test
  void listBody_reportsElementsByIndex() throws Exception {
    String body =
        """
        [{"label": "Large"}, {"label": " "}]
        """;
    mockMvc
        .perform(post("/probe/options").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.errors.length()").value(1))
        .andExpect(jsonPath("$.errors[0].field").value("[1].label"))
        .andExpect(jsonPath("$.errors[0].code").value("NotBlank"));
  }

  @Test
  void queryParameters_areReportedByTheirRequestNames() throws Exception {
    mockMvc
        .perform(get("/probe/search").param("page_size", "0").param("tag", "spicy", ""))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.errors.length()").value(2))
        .andExpect(jsonPath("$.errors[0].field").value("page_size"))
        .andExpect(jsonPath("$.errors[0].code").value("Min"))
        .andExpect(jsonPath("$.errors[0].message").value("must be greater than or equal to 1"))
        .andExpect(jsonPath("$.errors[1].field").value("tag[1]"))
        .andExpect(jsonPath("$.errors[1].code").value("NotBlank"));
  }

  @Test
  void queryParameter_wrongType_isReportedAsTypeMismatch() throws Exception {
    mockMvc
        .perform(get("/probe/search").param("page_size", "ten"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.errors[0].field").value("page_size"))
        .andExpect(jsonPath("$.errors[0].code").value("TypeMismatch"))
        .andExpect(jsonPath("$.errors[0].message").value("must be a number"));
  }

  @Test
  void queryParameter_missing_isRequired() throws Exception {
    mockMvc
        .perform(get("/probe/search"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value("page_size"))
        .andExpect(jsonPath("$.errors[0].code").value("NotNull"))
        .andExpect(jsonPath("$.errors[0].message").value("is required"));
  }

  @Test
  void queryParameter_isTrimmed() throws Exception {
    mockMvc
        .perform(get("/probe/search").param("page_size", "5").param("q", "  noodles  "))
        .andExpect(status().isOk())
        .andExpect(content().string("noodles"));
  }

  @Test
  void pathVariableAndHeader_areReportedByTheirNames() throws Exception {
    mockMvc
        .perform(get("/probe/menus/{menu}", "Not_A_Slug").header("X-Store", "Main Street"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors.length()").value(2))
        .andExpect(jsonPath("$.errors[0].field").value("X-Store"))
        .andExpect(jsonPath("$.errors[0].code").value("Slug"))
        .andExpect(jsonPath("$.errors[1].field").value("menu"))
        .andExpect(jsonPath("$.errors[1].code").value("Slug"));
  }

  @Test
  void pathVariable_wrongType_isReportedAsTypeMismatch() throws Exception {
    mockMvc
        .perform(get("/probe/orders/{orderId}", "not-a-uuid"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value("orderId"))
        .andExpect(jsonPath("$.errors[0].code").value("TypeMismatch"))
        .andExpect(jsonPath("$.errors[0].message").value("must be a UUID"));
  }

  /** Request for the probe endpoint, with every shared rule. */
  record ItemRequest(
      @NotBlank @Size(max = 80) String name,
      @NotNull @Slug String slug,
      @NotNull @MoneyAmount BigDecimal price,
      @PhoneNumber String phone,
      @KeepWhitespace @Size(max = 40) String secretPhrase,
      @NotEmpty @Size(max = 5) List<@Valid OptionRequest> options,
      @Valid HoursRequest hours) {}

  /** A nested list element. */
  record OptionRequest(
      @NotBlank @Size(max = 40) String label,
      @MoneyAmount(allowNegative = true) BigDecimal priceDelta) {}

  /** A nested object with a cross-field rule. */
  @TimeRange
  record HoursRequest(LocalTime start, LocalTime end) implements RangeBounds<LocalTime> {

    @Override
    public LocalTime rangeStart() {
      return start;
    }

    @Override
    public LocalTime rangeEnd() {
      return end;
    }
  }

  @RestController
  static class ProbeController {

    @PostMapping(value = "/probe/items", consumes = MediaType.APPLICATION_JSON_VALUE)
    ItemRequest create(@Valid @RequestBody ItemRequest request) {
      return request;
    }

    @PostMapping(value = "/probe/options", consumes = MediaType.APPLICATION_JSON_VALUE)
    int options(@RequestBody List<@Valid OptionRequest> options) {
      return options.size();
    }

    @GetMapping("/probe/search")
    String search(
        @RequestParam("page_size") @Min(1) @Max(100) int pageSize,
        @RequestParam(name = "tag", required = false) List<@NotBlank @Size(max = 20) String> tags,
        @RequestParam(name = "q", required = false) @Size(max = 50) String query) {
      return query == null ? "" : query;
    }

    @GetMapping("/probe/menus/{menu}")
    String menu(@PathVariable @Slug String menu, @RequestHeader("X-Store") @Slug String store) {
      return menu + store;
    }

    @GetMapping("/probe/orders/{orderId}")
    String order(@PathVariable java.util.UUID orderId) {
      return orderId.toString();
    }
  }
}
