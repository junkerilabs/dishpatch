package dev.manish.dishpatch.shared.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Pins the paging contract from ADR 0012 as Spring Data's web support delivers it with our
 * settings: default and maximum page size, the response shape, and the sort allow-list.
 */
@WebMvcTest(PagingConventionsTest.ItemsController.class)
// Security is not under test here; every route is denied until an endpoint story opens it.
@AutoConfigureMockMvc(addFilters = false)
@Import(PagingConventionsTest.ItemsController.class)
class PagingConventionsTest {

  private static final int TOTAL_ITEMS = 230;

  @Autowired private MockMvc mockMvc;

  @Test
  void list_noPagingParameters_returnsFirstPageOfFifty() throws Exception {
    mockMvc
        .perform(get("/items"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content.length()").value(50))
        .andExpect(jsonPath("$.content[0]").value(0))
        .andExpect(jsonPath("$.page.number").value(0))
        .andExpect(jsonPath("$.page.size").value(50))
        .andExpect(jsonPath("$.page.totalElements").value(TOTAL_ITEMS))
        .andExpect(jsonPath("$.page.totalPages").value(5));
  }

  @Test
  void list_sizeAboveMaximum_isCappedAtOneHundred() throws Exception {
    mockMvc
        .perform(get("/items").param("size", "5000"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content.length()").value(100))
        .andExpect(jsonPath("$.page.size").value(100));
  }

  @Test
  void list_secondPage_startsAfterTheFirst() throws Exception {
    mockMvc
        .perform(get("/items").param("page", "1").param("size", "10"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[0]").value(10))
        .andExpect(jsonPath("$.page.number").value(1));
  }

  @Test
  void list_sortByAllowedProperty_isAccepted() throws Exception {
    mockMvc.perform(get("/items").param("sort", "name,desc")).andExpect(status().isOk());
  }

  @Test
  void list_sortByPropertyNotOnTheList_isBadRequest() throws Exception {
    mockMvc.perform(get("/items").param("sort", "secret")).andExpect(status().isBadRequest());
  }

  /**
   * Spring Data decodes the sort value a second time, so a lone {@code %} used to escape as a
   * server error. It is a malformed request, for a page and for a bare sort alike (KAN-335).
   */
  @ParameterizedTest
  @ValueSource(strings = {"zj<%=4841*8391%>zj", "#{%x(sleep 15)}", "name%"})
  void list_sortSpringDataCannotDecode_isBadRequest(String sort) throws Exception {
    mockMvc.perform(get("/items").param("sort", sort)).andExpect(status().isBadRequest());
    mockMvc.perform(get("/sorted").param("sort", sort)).andExpect(status().isBadRequest());
  }

  /** Only an undecodable sort becomes a 400; a broken default stays the server error it is. */
  @Test
  void brokenPageDefault_staysServerError() throws Exception {
    mockMvc
        .perform(get("/broken-default").param("sort", "name"))
        .andExpect(status().isInternalServerError());
  }

  @Test
  void bareSort_sortSpringDataCanRead_isAccepted() throws Exception {
    mockMvc.perform(get("/sorted").param("sort", "name,desc")).andExpect(status().isOk());
  }

  @RestController
  static class ItemsController {

    private static final SortAllowlist SORTABLE = SortAllowlist.of("name");
    private static final List<Integer> ITEMS = IntStream.range(0, TOTAL_ITEMS).boxed().toList();

    @GetMapping("/items")
    PagedModel<Integer> list(Pageable pageable) {
      Pageable checked = SORTABLE.apply(pageable);
      int from = (int) Math.min(checked.getOffset(), ITEMS.size());
      int to = Math.min(from + checked.getPageSize(), ITEMS.size());
      return new PagedModel<>(new PageImpl<>(ITEMS.subList(from, to), checked, ITEMS.size()));
    }

    @GetMapping("/broken-default")
    String brokenDefault(@PageableDefault(size = 0) Pageable pageable) {
      return pageable.toString();
    }

    @GetMapping("/sorted")
    List<String> sorted(Sort sort) {
      return sort.stream().map(Sort.Order::getProperty).toList();
    }
  }
}
