package dev.manish.dishpatch.location.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class LocationCategoryTest {

  @Test
  void newCategory_isTrimmedAndInUse() {
    LocationCategory category = new LocationCategory("  Pizza ", 2);

    assertThat(category.getName()).isEqualTo("Pizza");
    assertThat(category.getPosition()).isEqualTo(2);
    assertThat(category.getArchivedAt()).isEmpty();
  }

  @Test
  void moveTo_negativePosition_isRefused() {
    LocationCategory category = new LocationCategory("Pizza", 0);

    assertThatIllegalArgumentException().isThrownBy(() -> category.moveTo(-1));
  }

  @Test
  void archive_keepsTheFirstMoment() {
    LocationCategory category = new LocationCategory("Pizza", 0);
    Instant first = Instant.parse("2026-12-20T07:00:00Z");

    category.archive(first);
    category.archive(first.plusSeconds(60));

    assertThat(category.getArchivedAt()).contains(first);
  }
}
