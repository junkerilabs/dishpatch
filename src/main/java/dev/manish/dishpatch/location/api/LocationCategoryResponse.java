package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.domain.LocationCategory;
import java.time.Instant;
import java.util.UUID;

/**
 * A location category as operators see it (KAN-160).
 *
 * @param id the category id
 * @param name its name
 * @param position where it sorts, lowest first
 * @param archivedAt when it was archived, or null while it is in use
 * @param version the version to send back in {@code If-Match}
 */
record LocationCategoryResponse(
    UUID id, String name, int position, Instant archivedAt, long version) {

  static LocationCategoryResponse of(LocationCategory category) {
    return new LocationCategoryResponse(
        category.getId(),
        category.getName(),
        category.getPosition(),
        category.getArchivedAt().orElse(null),
        category.getVersion());
  }
}
