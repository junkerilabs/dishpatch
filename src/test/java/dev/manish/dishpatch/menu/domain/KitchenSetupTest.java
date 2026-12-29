package dev.manish.dishpatch.menu.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class KitchenSetupTest {

  private static final Instant NOW = Instant.parse("2027-01-04T12:00:00Z");
  private static final UUID LOCATION = UUID.randomUUID();

  @Test
  void change_keepsWhenTicketIsLate() {
    KitchenSetup setup = new KitchenSetup(LOCATION);

    setup.change(8, 15, NOW);

    assertThat(setup.getLateYellowMinutes()).isEqualTo(8);
    assertThat(setup.getLateRedMinutes()).isEqualTo(15);
  }

  @ParameterizedTest
  @CsvSource({"0, 10", "10, 10", "20, 10", "10, 241"})
  void change_timesOutOfOrder_isRefused(int yellow, int red) {
    KitchenSetup setup = new KitchenSetup(LOCATION);

    assertThatIllegalArgumentException().isThrownBy(() -> setup.change(yellow, red, NOW));
  }

  @Test
  void removedStation_keepsItsName() {
    KitchenStation grill = new KitchenStation(LOCATION, " Grill ", "#1f8a4c", 0);

    grill.archive(NOW);

    assertThat(grill.isArchived()).isTrue();
    assertThat(grill.getName()).isEqualTo("Grill");
  }

  @ParameterizedTest
  @ValueSource(strings = {"green", "#1F8A4C", "#1f8a4", ""})
  void station_colorWrittenAnotherWay_isRefused(String color) {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new KitchenStation(LOCATION, "Grill", color, 0));
  }
}
