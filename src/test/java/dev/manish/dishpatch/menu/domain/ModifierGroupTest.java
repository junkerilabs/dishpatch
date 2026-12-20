package dev.manish.dishpatch.menu.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModifierGroupTest {

  @Test
  void newGroup_isOptionalWithNoLimit() {
    ModifierGroup group = ModifierGroup.brandWide("Toppings");

    assertThat(group.getLocationId()).isEmpty();
    assertThat(group.getMinChoices()).isZero();
    assertThat(group.getMaxChoices()).isEmpty();
    assertThat(group.getChoices()).isEmpty();
    assertThat(group.isArchived()).isFalse();
    assertThat(group.getVersion()).isZero();
    UUID location = UUID.randomUUID();
    assertThat(ModifierGroup.forLocation(location, "Sauce").getLocationId()).contains(location);
  }

  @Test
  void limits_areChecked() {
    ModifierGroup group = ModifierGroup.brandWide("Size");

    group.limitChoices(1, 1);
    assertThat(group.getMinChoices()).isEqualTo(1);
    assertThat(group.getMaxChoices()).hasValue(1);

    group.limitChoices(2);
    assertThat(group.getMaxChoices()).isEmpty();

    assertThatIllegalArgumentException().isThrownBy(() -> group.limitChoices(-1));
    assertThatIllegalArgumentException().isThrownBy(() -> group.limitChoices(51));
    assertThatIllegalArgumentException().isThrownBy(() -> group.limitChoices(0, 0));
    assertThatIllegalArgumentException().isThrownBy(() -> group.limitChoices(0, 51));
    assertThatIllegalArgumentException().isThrownBy(() -> group.limitChoices(3, 2));
  }

  @Test
  void choices_areAddedInOrderAndCanChange() {
    ModifierGroup group = ModifierGroup.brandWide("Size");

    ModifierChoice small = group.addChoice("Small", BigDecimal.ZERO);
    ModifierChoice large = group.addChoice("Large", new BigDecimal("1.5"));

    assertThat(group.getChoices()).containsExactly(small, large);
    assertThat(small.getSortOrder()).contains(0);
    assertThat(large.getSortOrder()).contains(1);
    assertThat(large.getPriceDelta()).isEqualTo(new BigDecimal("1.50"));
    assertThat(large.isAvailable()).isTrue();

    large.change("Extra large", new BigDecimal("2"));
    large.makeAvailable(false);
    large.archive(Instant.parse("2026-12-19T12:00:00Z"));

    assertThat(large.getName()).isEqualTo("Extra large");
    assertThat(large.isAvailable()).isFalse();
    assertThat(large.isArchived()).isTrue();
    assertThat(large.getSortOrder()).isEmpty();
    assertThat(group.addChoice("Medium", BigDecimal.ONE).getSortOrder()).contains(1);
    assertThat(small.isArchived()).isFalse();
  }

  @Test
  void archiveAndRestore_andRename() {
    ModifierGroup group = ModifierGroup.brandWide("Size");

    group.rename("Cup size");
    group.archive(Instant.parse("2026-12-19T12:00:00Z"));
    assertThat(group.isArchived()).isTrue();
    group.restore();

    assertThat(group.isArchived()).isFalse();
    assertThat(group.getName()).isEqualTo("Cup size");
  }
}
