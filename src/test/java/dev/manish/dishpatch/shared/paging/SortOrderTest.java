package dev.manish.dishpatch.shared.paging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.paging.SortField.Direction;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.domain.Sort;

class SortOrderTest {

  private static final Set<String> ALLOWED = Set.of("createdAt", "name");

  @Test
  void parse_noParametersNoDefault_sortsById() {
    assertThat(SortOrder.parse(List.of(), ALLOWED, "").fields())
        .containsExactly(new SortField("id", Direction.ASC));
  }

  @Test
  void parse_defaultWithSeveralKeys_appliesThemThenId() {
    assertThat(SortOrder.parse(List.of(), ALLOWED, "name;createdAt,desc").fields())
        .containsExactly(
            new SortField("name", Direction.ASC),
            new SortField("createdAt", Direction.DESC),
            new SortField("id", Direction.DESC));
  }

  @Test
  void parse_requestParameters_overrideDefault() {
    assertThat(SortOrder.parse(List.of("name"), ALLOWED, "createdAt,desc").fields())
        .containsExactly(new SortField("name", Direction.ASC), new SortField("id", Direction.ASC));
  }

  @Test
  void parse_directionIsCaseInsensitiveAndTrimmed() {
    assertThat(SortOrder.parse(List.of(" name , DESC "), ALLOWED, "").fields())
        .containsExactly(
            new SortField("name", Direction.DESC), new SortField("id", Direction.DESC));
  }

  @Test
  void parse_explicitId_isNotRepeated() {
    assertThat(SortOrder.parse(List.of("id,desc", "name"), ALLOWED, "").fields())
        .containsExactly(new SortField("id", Direction.DESC), new SortField("name", Direction.ASC));
  }

  @ParameterizedTest
  @ValueSource(strings = {"password", "name,sideways", "name,asc,extra", "", ",asc"})
  void parse_badKey_isRejected(String key) {
    assertThatThrownBy(() -> SortOrder.parse(List.of(key), ALLOWED, ""))
        .isInstanceOf(InvalidPageRequestException.class)
        .extracting("parameter")
        .isEqualTo("sort");
  }

  @Test
  void parse_repeatedProperty_isRejected() {
    assertThatThrownBy(() -> SortOrder.parse(List.of("name", "name,desc"), ALLOWED, ""))
        .isInstanceOf(InvalidPageRequestException.class);
  }

  @Test
  void parse_rejection_doesNotRepeatProperty() {
    assertThatThrownBy(() -> SortOrder.parse(List.of("password_hash"), ALLOWED, ""))
        .hasMessageNotContaining("password_hash");
  }

  @Test
  void toSort_keepsOrderAndDirections() {
    Sort sort = SortOrder.parse(List.of("createdAt,desc"), ALLOWED, "").toSort();

    assertThat(sort.toList()).containsExactly(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));
  }
}
