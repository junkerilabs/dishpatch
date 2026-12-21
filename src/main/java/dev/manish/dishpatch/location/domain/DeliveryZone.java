package dev.manish.dishpatch.location.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.geom.PrecisionModel;

/**
 * An area a location delivers to: a radius around the location's point, or a drawn area. A zone may
 * set its own delivery fee and minimum order; otherwise the location's apply.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "delivery_zones")
public class DeliveryZone extends TenantOwnedEntity {

  /** The most zones one location may have, which keeps every zone list small. */
  public static final int MAX_PER_LOCATION = 20;

  /** The widest radius a zone may have, in metres. */
  public static final int MAX_RADIUS_METERS = 100_000;

  private static final GeometryFactory WGS84 = new GeometryFactory(new PrecisionModel(), 4326);

  /** How a zone's shape is given. */
  public enum Kind {
    /** A circle around the location's point. */
    RADIUS,
    /** A drawn area. */
    AREA
  }

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false)
  private String name;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private Kind kind;

  private Integer radiusMeters;

  private Polygon area;

  private BigDecimal deliveryFee;

  private BigDecimal minOrderAmount;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected DeliveryZone() {}

  /**
   * A new zone of a location.
   *
   * @param locationId the location
   * @param shape where it delivers
   * @param terms its name, fee and minimum order
   */
  public DeliveryZone(UUID locationId, Shape shape, Terms terms) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    apply(shape, terms);
  }

  /**
   * Replaces the zone's shape and terms.
   *
   * @param shape where it delivers
   * @param terms its name, fee and minimum order
   */
  public void change(Shape shape, Terms terms) {
    apply(shape, terms);
  }

  private void apply(Shape shape, Terms terms) {
    Objects.requireNonNull(shape, "shape");
    Objects.requireNonNull(terms, "terms");
    this.kind = shape.kind();
    this.radiusMeters = shape.radiusMeters();
    this.area = shape.area();
    this.name = terms.name();
    this.deliveryFee = terms.deliveryFee();
    this.minOrderAmount = terms.minOrderAmount();
  }

  /**
   * The location the zone belongs to.
   *
   * @return the location id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * The zone's name, shown to staff and customers.
   *
   * @return the name
   */
  public String getName() {
    return name;
  }

  /**
   * How the shape is given.
   *
   * @return radius or area
   */
  public Kind getKind() {
    return kind;
  }

  /**
   * The radius of a radius zone.
   *
   * @return metres, or empty for an area zone
   */
  public Optional<Integer> getRadiusMeters() {
    return Optional.ofNullable(radiusMeters);
  }

  /**
   * The corners of an area zone, in order, without the closing repeat of the first corner.
   *
   * @return the corners, or an empty list for a radius zone
   */
  public List<Coordinates> getBoundary() {
    if (area == null) {
      return List.of();
    }
    Coordinate[] ring = area.getExteriorRing().getCoordinates();
    return Arrays.stream(ring, 0, ring.length - 1)
        .map(at -> new Coordinates(at.getY(), at.getX()))
        .toList();
  }

  /**
   * The zone's own delivery fee.
   *
   * @return the fee, or empty to use the location's
   */
  public Optional<BigDecimal> getDeliveryFee() {
    return Optional.ofNullable(deliveryFee);
  }

  /**
   * The zone's own minimum order.
   *
   * @return the amount, or empty to use the location's
   */
  public Optional<BigDecimal> getMinOrderAmount() {
    return Optional.ofNullable(minOrderAmount);
  }

  /**
   * The version that If-Match checks.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }

  /**
   * Where a zone delivers.
   *
   * @param kind radius or area
   * @param radiusMeters the radius, for a radius zone
   * @param area the area, for an area zone
   */
  public record Shape(Kind kind, Integer radiusMeters, Polygon area) {

    /**
     * A circle around the location's point.
     *
     * @param meters the radius, from 1 to 100,000 metres
     * @return the shape
     * @throws IllegalArgumentException when the radius is out of range
     */
    public static Shape radius(int meters) {
      if (meters < 1 || meters > MAX_RADIUS_METERS) {
        throw new IllegalArgumentException("A radius must be 1 to 100000 metres");
      }
      return new Shape(Kind.RADIUS, meters, null);
    }

    /**
     * A drawn area. The first corner need not be repeated at the end.
     *
     * @param corners at least three corners, in order around the area
     * @return the shape
     * @throws IllegalArgumentException when there are too few corners or the edges cross
     */
    public static Shape area(List<Coordinates> corners) {
      List<Coordinate> ring =
          new ArrayList<>(
              corners.stream().map(at -> new Coordinate(at.longitude(), at.latitude())).toList());
      if (ring.size() > 1 && ring.getFirst().equals2D(ring.getLast())) {
        ring.removeLast();
      }
      if (ring.stream().distinct().count() < 3) {
        throw new IllegalArgumentException("An area needs at least three different corners");
      }
      ring.add(ring.getFirst());
      Polygon polygon = WGS84.createPolygon(ring.toArray(Coordinate[]::new));
      if (!polygon.isValid()) {
        throw new IllegalArgumentException("An area's edges must not cross");
      }
      return new Shape(Kind.AREA, null, polygon);
    }
  }

  /**
   * A zone's name and money terms.
   *
   * @param name the name, such as {@code Downtown}
   * @param deliveryFee the zone's delivery fee, or null for the location's
   * @param minOrderAmount the zone's minimum order, or null for the location's
   */
  public record Terms(String name, BigDecimal deliveryFee, BigDecimal minOrderAmount) {

    /** Checks the name is present. */
    public Terms {
      Objects.requireNonNull(name, "name");
    }
  }
}
