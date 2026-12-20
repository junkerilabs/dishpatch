package dev.manish.dishpatch.menu.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MenuCategoryTest {

  private static final UUID LOCATION = UUID.randomUUID();

  @Test
  void brandWide_hasNoLocationAndTrimsText() {
    MenuCategory category = MenuCategory.brandWide("  Drinks ", "  ", 2);

    assertThat(category.getLocationId()).isEmpty();
    assertThat(category.getName()).isEqualTo("Drinks");
    assertThat(category.getDescription()).isEmpty();
    assertThat(category.getSortOrder()).contains(2);
    assertThat(category.isArchived()).isFalse();
    assertThat(category.getVersion()).isZero();
  }

  @Test
  void forLocation_belongsToTheLocation() {
    MenuCategory category = MenuCategory.forLocation(LOCATION, "Specials", "Today only", 0);

    assertThat(category.getLocationId()).contains(LOCATION);
    assertThat(category.getDescription()).contains("Today only");
    assertThatNullPointerException().isThrownBy(() -> MenuCategory.forLocation(null, "x", "", 0));
  }

  @Test
  void badValues_areRefused() {
    assertThatIllegalArgumentException().isThrownBy(() -> MenuCategory.brandWide(" ", "", 0));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> MenuCategory.brandWide("x".repeat(101), "", 0));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> MenuCategory.brandWide("Drinks", "x".repeat(501), 0));
    assertThatIllegalArgumentException().isThrownBy(() -> MenuCategory.brandWide("Drinks", "", -1));
  }

  @Test
  void archive_freesThePositionAndRestorePutsItBack() {
    MenuCategory category = MenuCategory.brandWide("Drinks", "", 3);

    category.archive(Instant.parse("2026-12-19T12:00:00Z"));

    assertThat(category.isArchived()).isTrue();
    assertThat(category.getSortOrder()).isEmpty();
    assertThatIllegalStateException().isThrownBy(() -> category.moveTo(1));

    category.restore(5);

    assertThat(category.isArchived()).isFalse();
    assertThat(category.getSortOrder()).contains(5);
    category.moveTo(0);
    assertThat(category.getSortOrder()).contains(0);
  }

  @Test
  void rename_changesNameAndDescription() {
    MenuCategory category = MenuCategory.brandWide("Drinks", "", 0);

    category.rename("Cold drinks", "Soda and juice");

    assertThat(category.getName()).isEqualTo("Cold drinks");
    assertThat(category.getDescription()).contains("Soda and juice");
  }
}
