package dev.manish.dishpatch.menu.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MenuItemTest {

  private static final UUID CATEGORY = UUID.randomUUID();
  private static final UUID LOCATION = UUID.randomUUID();
  private static final Instant NOON = Instant.parse("2026-12-19T12:00:00Z");

  @Test
  void brandWide_startsAvailableWithItsPriceAtTwoDecimals() {
    MenuItem item = MenuItem.brandWide(CATEGORY, " Cola ", "", new BigDecimal("2.5"), 0);

    assertThat(item.getLocationId()).isEmpty();
    assertThat(item.getCategoryId()).isEqualTo(CATEGORY);
    assertThat(item.getName()).isEqualTo("Cola");
    assertThat(item.getDescription()).isEmpty();
    assertThat(item.getPrice()).isEqualTo(new BigDecimal("2.50"));
    assertThat(item.getAvailability()).isEqualTo(Availability.AVAILABLE);
    assertThat(item.getSoldOutUntil()).isEmpty();
    assertThat(item.getTags()).isEmpty();
    assertThat(item.getImageUrl()).isEmpty();
    assertThat(item.getModifierGroupIds()).isEmpty();
    assertThat(item.getSortOrder()).contains(0);
    assertThat(item.isArchived()).isFalse();
    assertThat(item.getVersion()).isZero();
  }

  @Test
  void forLocation_belongsToTheLocation() {
    MenuItem item = MenuItem.forLocation(CATEGORY, LOCATION, "Soup", "Hot", BigDecimal.TEN, 1);

    assertThat(item.getLocationId()).contains(LOCATION);
    assertThat(item.getDescription()).contains("Hot");
    assertThatNullPointerException()
        .isThrownBy(() -> MenuItem.forLocation(CATEGORY, null, "Soup", "", BigDecimal.ONE, 0));
  }

  @Test
  void price_negativeOrPastTheCent_isRefused() {
    MenuItem item = MenuItem.brandWide(CATEGORY, "Cola", "", BigDecimal.ONE, 0);

    assertThatIllegalArgumentException().isThrownBy(() -> item.reprice(new BigDecimal("-0.01")));
    assertThatIllegalArgumentException().isThrownBy(() -> item.reprice(new BigDecimal("1.005")));
    item.reprice(new BigDecimal("3.10"));
    assertThat(item.getPrice()).isEqualTo(new BigDecimal("3.10"));
  }

  @Test
  void soldOutUntil_comesBackByItselfAtThatTime() {
    MenuItem item = MenuItem.brandWide(CATEGORY, "Cola", "", BigDecimal.ONE, 0);

    item.soldOutUntil(NOON);

    assertThat(item.getSoldOutUntil()).contains(NOON);
    assertThat(item.availabilityAt(NOON.minusSeconds(1))).isEqualTo(Availability.SOLD_OUT);
    assertThat(item.availabilityAt(NOON)).isEqualTo(Availability.AVAILABLE);
  }

  @Test
  void soldOut_withoutTime_staysUntilStaffChangeIt() {
    MenuItem item = MenuItem.brandWide(CATEGORY, "Cola", "", BigDecimal.ONE, 0);
    item.soldOutUntil(NOON);

    item.soldOut();

    assertThat(item.getSoldOutUntil()).isEmpty();
    assertThat(item.availabilityAt(NOON.plusSeconds(3600))).isEqualTo(Availability.SOLD_OUT);

    item.makeAvailable(Availability.HIDDEN);

    assertThat(item.availabilityAt(NOON)).isEqualTo(Availability.HIDDEN);
    assertThatIllegalArgumentException()
        .isThrownBy(() -> item.makeAvailable(Availability.SOLD_OUT));
  }

  @Test
  void tagsAndImage_areChecked() {
    MenuItem item = MenuItem.brandWide(CATEGORY, "Cola", "", BigDecimal.ONE, 0);

    item.tag(List.of(" soda ", "cold"));
    item.showImage("https://images.test/cola.png");

    assertThat(item.getTags()).containsExactly("soda", "cold");
    assertThat(item.getImageUrl()).contains("https://images.test/cola.png");
    assertThatIllegalArgumentException().isThrownBy(() -> item.tag(Collections.nCopies(21, "tag")));
    assertThatIllegalArgumentException().isThrownBy(() -> item.showImage("http://images.test/a"));
    item.showImage("");
    assertThat(item.getImageUrl()).isEmpty();
  }

  @Test
  void modifierGroups_keepTheirOrderAndAppearOnce() {
    MenuItem item = MenuItem.brandWide(CATEGORY, "Cola", "", BigDecimal.ONE, 0);
    UUID size = UUID.randomUUID();
    UUID ice = UUID.randomUUID();

    item.offerModifierGroups(List.of(size, ice));

    assertThat(item.getModifierGroupIds()).containsExactly(size, ice);
    UUID straw = UUID.randomUUID();
    item.offerModifierGroups(List.of(ice, straw, size));
    assertThat(item.getModifierGroupIds()).containsExactly(ice, straw, size);
    item.offerModifierGroups(List.of(size, ice));
    assertThat(item.getModifierGroupIds()).containsExactly(size, ice);
    assertThatIllegalArgumentException()
        .isThrownBy(() -> item.offerModifierGroups(List.of(size, size)));
  }

  @Test
  void archive_freesThePositionAndRestorePutsItBack() {
    MenuItem item = MenuItem.brandWide(CATEGORY, "Cola", "", BigDecimal.ONE, 4);
    final UUID other = UUID.randomUUID();

    item.archive(NOON);

    assertThat(item.isArchived()).isTrue();
    assertThat(item.getSortOrder()).isEmpty();
    assertThatIllegalStateException().isThrownBy(() -> item.moveTo(other, 0));

    item.restore(2);
    item.moveTo(other, 1);
    item.describe("Diet cola", "No sugar");

    assertThat(item.getCategoryId()).isEqualTo(other);
    assertThat(item.getSortOrder()).contains(1);
    assertThat(item.getName()).isEqualTo("Diet cola");
    assertThat(item.getDescription()).contains("No sugar");
  }

  @Test
  void cater_keepsTheMenusAndQuantities_andRefusesQuantitiesOutOfOrder() {
    MenuItem item = MenuItem.brandWide(CATEGORY, "Momo tray", "", BigDecimal.TEN, 0);
    assertThat(item.getOfferedFor()).isEmpty();

    item.cater(OfferedFor.CATERING, 10, 200);

    assertThat(item.getOfferedFor()).contains(OfferedFor.CATERING);
    assertThat(item.getCateringMinQuantity()).contains(10);
    assertThat(item.getCateringMaxQuantity()).contains(200);

    item.cater(null, null, null);
    assertThat(item.getOfferedFor()).isEmpty();
    assertThat(item.getCateringMinQuantity()).isEmpty();
    assertThat(item.getCateringMaxQuantity()).isEmpty();

    assertThatIllegalArgumentException().isThrownBy(() -> item.cater(null, 10, 9));
    assertThatIllegalArgumentException().isThrownBy(() -> item.cater(null, 0, null));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> item.cater(null, null, MenuItem.MAX_CATERING_QUANTITY + 1));
  }
}
