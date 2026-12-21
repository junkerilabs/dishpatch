package dev.manish.dishpatch.location.domain;

/**
 * A point on the map in WGS 84 degrees.
 *
 * @param latitude degrees north, from -90 to 90
 * @param longitude degrees east, from -180 to 180
 */
public record Coordinates(double latitude, double longitude) {

  /** Refuses coordinates off the map. */
  public Coordinates {
    if (latitude < -90 || latitude > 90 || longitude < -180 || longitude > 180) {
      throw new IllegalArgumentException("Coordinates out of range");
    }
  }
}
