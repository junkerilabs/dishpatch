package dev.manish.dishpatch.shared.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class SortAllowlistTest {

  private final SortAllowlist sortable = SortAllowlist.of("name", "createdAt");

  @Test
  void apply_allowedProperty_keepsItAndAddsIdLast() {
    Pageable result = sortable.apply(PageRequest.of(2, 25, Sort.by(Sort.Order.desc("createdAt"))));

    assertThat(result.getPageNumber()).isEqualTo(2);
    assertThat(result.getPageSize()).isEqualTo(25);
    assertThat(result.getSort())
        .containsExactly(Sort.Order.desc("createdAt"), Sort.Order.asc("id"));
  }

  @Test
  void apply_noSort_sortsById() {
    Pageable result = sortable.apply(PageRequest.of(0, 50));

    assertThat(result.getSort()).containsExactly(Sort.Order.asc("id"));
  }

  @Test
  void apply_idAlreadyRequested_keepsTheClientsDirection() {
    Pageable result = sortable.apply(PageRequest.of(0, 50, Sort.by(Sort.Order.desc("id"))));

    assertThat(result.getSort()).containsExactly(Sort.Order.desc("id"));
  }

  @Test
  void apply_propertyNotOnTheList_isBadRequestNamingTheAllowedProperties() {
    Pageable request = PageRequest.of(0, 50, Sort.by("passwordHash"));

    assertThatThrownBy(() -> sortable.apply(request))
        .isInstanceOfSatisfying(
            ResponseStatusException.class,
            e -> {
              assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
              assertThat(e.getReason())
                  .isEqualTo("Sorting is supported only by: createdAt, id, name")
                  .doesNotContain("passwordHash");
            });
  }

  @Test
  void apply_unpaged_staysUnpagedWithTheStableSort() {
    Pageable result = sortable.apply(Pageable.unpaged(Sort.by("name")));

    assertThat(result.isUnpaged()).isTrue();
    assertThat(result.getSort()).containsExactly(Sort.Order.asc("name"), Sort.Order.asc("id"));
  }
}
