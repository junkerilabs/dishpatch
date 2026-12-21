package dev.manish.dishpatch.location.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DeliveryZoneTest {

  private static final List<Coordinates> TRIANGLE =
      List.of(new Coordinates(1, 1), new Coordinates(1, 2), new Coordinates(2, 2));

  @Test
  void area_closesTheRingAndGivesTheCornersBackWithoutTheRepeat() {
    DeliveryZone zone =
        new DeliveryZone(
            UUID.randomUUID(),
            DeliveryZone.Shape.area(TRIANGLE),
            new DeliveryZone.Terms("North", new BigDecimal("2.00"), null));

    assertThat(zone.getKind()).isEqualTo(DeliveryZone.Kind.AREA);
    assertThat(zone.getBoundary()).containsExactlyElementsOf(TRIANGLE);
    assertThat(zone.getRadiusMeters()).isEmpty();
    assertThat(zone.getDeliveryFee()).contains(new BigDecimal("2.00"));
    assertThat(zone.getMinOrderAmount()).isEmpty();
  }

  @Test
  void area_givenClosed_isTheSameArea() {
    List<Coordinates> closed =
        List.of(TRIANGLE.get(0), TRIANGLE.get(1), TRIANGLE.get(2), TRIANGLE.get(0));

    assertThat(DeliveryZone.Shape.area(closed).area())
        .isEqualTo(DeliveryZone.Shape.area(TRIANGLE).area());
  }

  @Test
  void area_withTooFewCornersOrCrossingEdges_isRefused() {
    assertThatThrownBy(
            () -> DeliveryZone.Shape.area(List.of(new Coordinates(1, 1), new Coordinates(1, 2))))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> DeliveryZone.Shape.area(List.of(new Coordinates(1, 1))))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            DeliveryZone.Shape.area(
                List.of(
                    new Coordinates(1, 1),
                    new Coordinates(2, 2),
                    new Coordinates(1, 2),
                    new Coordinates(2, 1))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("cross");
  }

  @Test
  void radius_keepsItsRangeAndChangesToAnArea() {
    DeliveryZone zone =
        new DeliveryZone(
            UUID.randomUUID(),
            DeliveryZone.Shape.radius(DeliveryZone.MAX_RADIUS_METERS),
            new DeliveryZone.Terms("Near", null, new BigDecimal("20.00")));

    assertThat(zone.getRadiusMeters()).contains(100_000);
    assertThat(zone.getBoundary()).isEmpty();
    zone.change(DeliveryZone.Shape.area(TRIANGLE), new DeliveryZone.Terms("Near", null, null));
    assertThat(zone.getRadiusMeters()).isEmpty();
    assertThat(zone.getName()).isEqualTo("Near");
    assertThatThrownBy(() -> DeliveryZone.Shape.radius(0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> DeliveryZone.Shape.radius(100_001))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
