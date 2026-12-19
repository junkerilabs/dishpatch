package dev.manish.dishpatch.menu.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.util.ReflectionUtils;

class MenuItemLocationOverrideTest {

  private static final UUID LOCATION = UUID.randomUUID();

  @Test
  void override_changesOnlyWhatIsSetAndCanBeCleared() {
    MenuItemLocationOverride override =
        new MenuItemLocationOverride(savedBrandWideItem(), LOCATION);

    assertThat(override.getLocationId()).isEqualTo(LOCATION);
    assertThat(override.getItemId()).isNotNull();
    assertThat(override.getPrice()).isEmpty();
    assertThat(override.getAvailability()).isEmpty();
    assertThat(override.getVersion()).isZero();

    override.reprice(new BigDecimal("2.75"));
    override.soldOutUntil(Instant.parse("2027-01-01T00:00:00Z"));

    assertThat(override.getPrice()).contains(new BigDecimal("2.75"));
    assertThat(override.getAvailability()).contains(Availability.SOLD_OUT);
    assertThat(override.getSoldOutUntil()).isPresent();

    override.soldOut();
    assertThat(override.getSoldOutUntil()).isEmpty();
    override.makeAvailable(Availability.HIDDEN);
    assertThat(override.getAvailability()).contains(Availability.HIDDEN);
    assertThatIllegalArgumentException()
        .isThrownBy(() -> override.makeAvailable(Availability.SOLD_OUT));

    override.clearPrice();
    override.clearAvailability();
    assertThat(override.getPrice()).isEmpty();
    assertThat(override.getAvailability()).isEmpty();
  }

  @Test
  void override_onLocationItem_isRefused() {
    MenuItem soup =
        MenuItem.forLocation(UUID.randomUUID(), LOCATION, "Soup", "", BigDecimal.ONE, 0);

    assertThatIllegalArgumentException()
        .isThrownBy(() -> new MenuItemLocationOverride(soup, LOCATION));
  }

  /** A brand-wide item with the id Hibernate would give it on save. */
  private static MenuItem savedBrandWideItem() {
    MenuItem item = MenuItem.brandWide(UUID.randomUUID(), "Cola", "", BigDecimal.ONE, 0);
    Field id = ReflectionUtils.findField(MenuItem.class, "id");
    ReflectionUtils.makeAccessible(id);
    ReflectionUtils.setField(id, item, UUID.randomUUID());
    return item;
  }
}
