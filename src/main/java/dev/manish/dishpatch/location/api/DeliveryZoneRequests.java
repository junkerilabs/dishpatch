package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.api.LocationRequests.AddressRequest;
import dev.manish.dishpatch.location.domain.Coordinates;
import dev.manish.dishpatch.location.domain.DeliveryZone;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;

/** Request bodies for delivery zones and delivery checks. */
final class DeliveryZoneRequests {

  private DeliveryZoneRequests() {}

  /**
   * A point on the map.
   *
   * @param latitude degrees north, from -90 to 90
   * @param longitude degrees east, from -180 to 180
   */
  @Schema(name = "PointRequest")
  record PointRequest(
      @NotNull @DecimalMin("-90") @DecimalMax("90") Double latitude,
      @NotNull @DecimalMin("-180") @DecimalMax("180") Double longitude) {

    Coordinates toCoordinates() {
      return new Coordinates(latitude, longitude);
    }
  }

  /**
   * A delivery zone: a radius around the location, or a drawn area.
   *
   * @param name the name staff and customers see
   * @param kind {@code RADIUS} or {@code AREA}
   * @param radiusMeters the radius in metres, for a radius zone only
   * @param boundary the corners in order, for an area zone only; the first need not be repeated
   * @param deliveryFee the zone's delivery fee, or null for the location's
   * @param minOrderAmount the zone's minimum order, or null for the location's
   */
  @Schema(name = "DeliveryZoneRequest")
  record DeliveryZoneRequest(
      @NotBlank @Size(max = 100) String name,
      @NotNull DeliveryZone.Kind kind,
      @Min(1) @Max(DeliveryZone.MAX_RADIUS_METERS) Integer radiusMeters,
      @Size(min = 3, max = 500) List<@NotNull @Valid PointRequest> boundary,
      @PositiveOrZero @Digits(integer = 10, fraction = 2) @Schema(type = "string")
          BigDecimal deliveryFee,
      @PositiveOrZero @Digits(integer = 10, fraction = 2) @Schema(type = "string")
          BigDecimal minOrderAmount) {

    /**
     * The zone's shape.
     *
     * @return the shape
     * @throws DomainException with {@code INVALID_DELIVERY_ZONE} when the fields do not match the
     *     kind or the area's edges cross
     */
    DeliveryZone.Shape toShape() {
      try {
        return switch (kind) {
          case RADIUS -> {
            if (radiusMeters == null || boundary != null) {
              throw new IllegalArgumentException(
                  "A radius zone needs radiusMeters and no boundary");
            }
            yield DeliveryZone.Shape.radius(radiusMeters);
          }
          case AREA -> {
            if (boundary == null || radiusMeters != null) {
              throw new IllegalArgumentException(
                  "An area zone needs a boundary and no radiusMeters");
            }
            yield DeliveryZone.Shape.area(
                boundary.stream().map(PointRequest::toCoordinates).toList());
          }
        };
      } catch (IllegalArgumentException e) {
        throw new DomainException(LocationErrorCode.INVALID_DELIVERY_ZONE, e.getMessage());
      }
    }

    DeliveryZone.Terms toTerms() {
      return new DeliveryZone.Terms(name.strip(), deliveryFee, minOrderAmount);
    }
  }

  /**
   * A place to check: a point, or an address to look up. Give exactly one.
   *
   * @param point where the customer is
   * @param address the customer's address
   */
  @Schema(name = "DeliveryCheckRequest")
  record DeliveryCheckRequest(@Valid PointRequest point, @Valid AddressRequest address) {}
}
