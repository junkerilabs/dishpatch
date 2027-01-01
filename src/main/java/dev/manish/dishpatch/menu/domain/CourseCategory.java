package dev.manish.dishpatch.menu.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.util.Objects;
import java.util.UUID;

/**
 * That a category's dishes belong to a course at a location, until staff say otherwise (KAN-486).
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "course_categories")
public class CourseCategory extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false)
  private UUID courseId;

  @Column(nullable = false, updatable = false)
  private UUID categoryId;

  /** For Hibernate, which creates instances when it loads rows. */
  protected CourseCategory() {}

  /**
   * A category served with a course.
   *
   * @param locationId the location
   * @param courseId the course
   * @param categoryId the category
   */
  public CourseCategory(UUID locationId, UUID courseId, UUID categoryId) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.courseId = Objects.requireNonNull(courseId, "courseId");
    this.categoryId = Objects.requireNonNull(categoryId, "categoryId");
  }

  /**
   * Moves the category to another course.
   *
   * @param courseId the course
   */
  public void moveTo(UUID courseId) {
    this.courseId = Objects.requireNonNull(courseId, "courseId");
  }

  /**
   * The course.
   *
   * @return the course id
   */
  public UUID getCourseId() {
    return courseId;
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
