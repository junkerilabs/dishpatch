package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.api.LocationSummaryResponse.CoordinatesResponse;
import dev.manish.dishpatch.location.domain.DeliveryZone;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * A delivery zone, for staff.
 *
 * @param id the zone id
 * @param name the name staff and customers see
 * @param kind {@code RADIUS} or {@code AREA}
 * @param radiusMeters the radius in metres, left out for an area zone
 * @param boundary the corners of an area zone, left out for a radius zone
 * @param deliveryFee the zone's own delivery fee, left out when the location's applies
 * @param minOrderAmount the zone's own minimum order, left out when the location's applies
 */
public record DeliveryZoneResponse(
    UUID id,
    String name,
    DeliveryZone.Kind kind,
    Integer radiusMeters,
    List<CoordinatesResponse> boundary,
    @Schema(type = "string") BigDecimal deliveryFee,
    @Schema(type = "string") BigDecimal minOrderAmount) {

  static DeliveryZoneResponse of(DeliveryZone zone) {
    List<CoordinatesResponse> corners =
        zone.getBoundary().stream()
            .map(at ->
                new CoordinatesResponse(
                    BigDecimal.valueOf(at.latitude()), BigDecimal.valueOf(at.longitude())))
            .toList();
    return new DeliveryZoneResponse(
        zone.getId(),
        zone.getName(),
        zone.getKind(),
        zone.getRadiusMeters().orElse(null),
        corners.isEmpty() ? null : corners,
        zone.getDeliveryFee().orElse(null),
        zone.getMinOrderAmount().orElse(null));
  }
}
