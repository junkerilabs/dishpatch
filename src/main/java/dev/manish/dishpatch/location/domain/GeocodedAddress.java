package dev.manish.dishpatch.location.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.PrecisionModel;

/**
 * The stored answer to one geocoding lookup: where an address is, or that Google found nothing.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "geocoded_addresses")
public class GeocodedAddress extends TenantOwnedEntity {

  private static final GeometryFactory WGS84 = new GeometryFactory(new PrecisionModel(), 4326);

  @Column(nullable = false, updatable = false)
  private String normalizedAddress;

  private Point point;

  @Column(nullable = false)
  private Instant geocodedAt;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected GeocodedAddress() {}

  /**
   * A new stored answer.
   *
   * @param normalizedAddress the address as looked up, already normalized
   * @param found where it is, or empty when Google found nothing
   * @param geocodedAt when Google answered
   */
  public GeocodedAddress(
      String normalizedAddress, Optional<Coordinates> found, Instant geocodedAt) {
    this.normalizedAddress = Objects.requireNonNull(normalizedAddress, "normalizedAddress");
    apply(found, geocodedAt);
  }

  /**
   * Replaces the answer with a newer one.
   *
   * @param found where the address is, or empty when Google found nothing
   * @param geocodedAt when Google answered
   */
  public void refresh(Optional<Coordinates> found, Instant geocodedAt) {
    apply(found, geocodedAt);
  }

  private void apply(Optional<Coordinates> found, Instant geocodedAt) {
    this.point =
        found
            .map(at -> WGS84.createPoint(new Coordinate(at.longitude(), at.latitude())))
            .orElse(null);
    this.geocodedAt = Objects.requireNonNull(geocodedAt, "geocodedAt");
  }

  /**
   * Whether the answer may still be used.
   *
   * @param now the current time
   * @param lifetime how long an answer may be kept
   * @return true while the answer is younger than the lifetime
   */
  public boolean isFresh(Instant now, Duration lifetime) {
    return geocodedAt.plus(lifetime).isAfter(now);
  }

  /**
   * Where the address is.
   *
   * @return the coordinates, or empty when Google found nothing
   */
  public Optional<Coordinates> getCoordinates() {
    return Optional.ofNullable(point).map(at -> new Coordinates(at.getY(), at.getX()));
  }

  /**
   * The address as looked up.
   *
   * @return the normalized address
   */
  public String getNormalizedAddress() {
    return normalizedAddress;
  }

  /**
   * When Google answered.
   *
   * @return the time of the lookup
   */
  public Instant getGeocodedAt() {
    return geocodedAt;
  }
}
