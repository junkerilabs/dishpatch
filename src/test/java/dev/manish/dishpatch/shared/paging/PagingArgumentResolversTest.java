package dev.manish.dishpatch.shared.paging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.shared.api.GlobalExceptionHandler;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

class PagingArgumentResolversTest {

  private MockMvc mockMvc;

  @BeforeEach
  void setUp() {
    PagingProperties properties = new PagingProperties(50, 100);
    mockMvc =
        MockMvcBuilders.standaloneSetup(new ListController())
            .setCustomArgumentResolvers(
                new PageRequestArgumentResolver(properties), new SortOrderArgumentResolver())
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
  }

  @Test
  void offset_noParameters_usesFirstPageAndDefaultSize() throws Exception {
    mockMvc.perform(get("/offset")).andExpect(content().string("page=0 size=50"));
  }

  @Test
  void offset_givenPageAndSize_usesThem() throws Exception {
    mockMvc
        .perform(get("/offset").param("page", "3").param("size", "20"))
        .andExpect(content().string("page=3 size=20"));
  }

  @Test
  void offset_sizeAboveMaximum_isCapped() throws Exception {
    mockMvc
        .perform(get("/offset").param("size", "100000"))
        .andExpect(content().string("page=0 size=100"));
  }

  @Test
  void offset_endpointPageSize_narrowsDefaultAndMaximum() throws Exception {
    mockMvc.perform(get("/offset/small")).andExpect(content().string("page=0 size=10"));
    mockMvc
        .perform(get("/offset/small").param("size", "99"))
        .andExpect(content().string("page=0 size=25"));
  }

  @Test
  void offset_endpointMaximumAboveApplicationMaximum_isCappedToApplicationMaximum()
      throws Exception {
    mockMvc
        .perform(get("/offset/large").param("size", "500"))
        .andExpect(content().string("page=0 size=100"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"-1", "abc", "1.5", "99999999999"})
  void offset_badPage_isBadRequest(String page) throws Exception {
    mockMvc
        .perform(get("/offset").param("page", page))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_PAGE_REQUEST"))
        .andExpect(jsonPath("$.detail").value(containsString("'page'")));
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "-5", "ten"})
  void offset_badSize_isBadRequest(String size) throws Exception {
    mockMvc.perform(get("/offset").param("size", size)).andExpect(status().isBadRequest());
  }

  @Test
  void offset_repeatedParameter_isBadRequest() throws Exception {
    mockMvc
        .perform(get("/offset").param("page", "1").param("page", "2"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void cursor_noParameters_isFirstPageWithDefaultLimit() throws Exception {
    mockMvc.perform(get("/cursor")).andExpect(content().string("limit=50 first"));
  }

  @Test
  void cursor_givenCursor_startsAfterIt() throws Exception {
    String cursor = Cursor.of("2026-12-18T10:00:00.000Z", "42").encode();

    mockMvc
        .perform(get("/cursor").param("cursor", cursor).param("limit", "500"))
        .andExpect(content().string("limit=100 after=2026-12-18T10:00:00.000Z|42"));
  }

  @Test
  void cursor_unreadableCursor_isBadRequest() throws Exception {
    mockMvc
        .perform(get("/cursor").param("cursor", "not a cursor"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void sort_noParameter_usesEndpointDefaultThenId() throws Exception {
    mockMvc.perform(get("/sorted")).andExpect(content().string("createdAt DESC, id DESC"));
  }

  @Test
  void sort_repeatedParameters_keepsOrderAndCommaForm() throws Exception {
    mockMvc
        .perform(get("/sorted").param("sort", "name,asc").param("sort", "createdAt,desc"))
        .andExpect(content().string("name ASC, createdAt DESC, id DESC"));
  }

  @Test
  void sort_propertyOutsideAllowList_isBadRequest() throws Exception {
    mockMvc.perform(get("/sorted").param("sort", "secret,asc")).andExpect(status().isBadRequest());
  }

  @Test
  void sort_parameterWithoutAllowList_failsAsServerError() throws Exception {
    MvcResult result =
        mockMvc
            .perform(get("/unsorted"))
            .andExpect(status().isInternalServerError())
            .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
            .andReturn();

    assertThat(result.getResolvedException())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("@SortableBy");
  }

  @RestController
  static class ListController {

    @GetMapping("/offset")
    String offset(OffsetPageRequest page) {
      return describe(page);
    }

    @GetMapping("/offset/small")
    String small(@PageSize(defaultSize = 10, max = 25) OffsetPageRequest page) {
      return describe(page);
    }

    @GetMapping("/offset/large")
    String large(@PageSize(defaultSize = 10, max = 1000) OffsetPageRequest page) {
      return describe(page);
    }

    @GetMapping("/cursor")
    String cursor(CursorPageRequest page) {
      return "limit="
          + page.limit()
          + page.cursor().map(c -> " after=" + String.join("|", c.values())).orElse(" first");
    }

    @GetMapping("/sorted")
    String sorted(
        @SortableBy(
                value = {"createdAt", "name"},
                defaultSort = "createdAt,desc")
            SortOrder sort) {
      return sort.fields().stream()
          .map(field -> field.property() + " " + field.direction())
          .collect(Collectors.joining(", "));
    }

    @GetMapping("/unsorted")
    String unsorted(SortOrder sort) {
      return sort.toString();
    }

    private static String describe(OffsetPageRequest page) {
      return "page=" + page.page() + " size=" + page.size();
    }
  }
}
