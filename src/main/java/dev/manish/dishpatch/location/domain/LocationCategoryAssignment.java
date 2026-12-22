package dev.manish.dishpatch.location.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.util.Objects;
import java.util.UUID;

/** That a location is in a category (KAN-160). */
@Entity
@Table(name = "location_category_assignments")
public class LocationCategoryAssignment extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false, updatable = false)
  private UUID categoryId;

  /** For Hibernate, which creates instances when it loads rows. */
  protected LocationCategoryAssignment() {}

  /**
   * Puts a location in a category.
   *
   * @param locationId the location
   * @param categoryId the category
   */
  public LocationCategoryAssignment(UUID locationId, UUID categoryId) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.categoryId = Objects.requireNonNull(categoryId, "categoryId");
  }

  /**
   * The category.
   *
   * @return the category id
   */
  public UUID getCategoryId() {
    return categoryId;
  }
}
