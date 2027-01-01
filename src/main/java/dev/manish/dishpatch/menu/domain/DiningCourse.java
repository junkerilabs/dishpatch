package dev.manish.dishpatch.menu.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A course of a meal, such as "Starters" (KAN-486). Courses are served in their order. A removed
 * one keeps its row, because orders name it.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "dining_courses")
public class DiningCourse extends TenantOwnedEntity {

  /** The longest name. */
  public static final int NAME_MAX = 30;

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false)
  private String name;

  @Column(nullable = false)
  private int sortOrder;

  // Queries leave removed courses out by it.
  @SuppressWarnings("UnusedVariable")
  private Instant archivedAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected DiningCourse() {}

  /**
   * A new course.
   *
   * @param locationId the location
   * @param name the name, 1 to 30 characters
   * @param sortOrder when it is served, from 0
   */
  public DiningCourse(UUID locationId, String name, int sortOrder) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    set(name, sortOrder);
  }

  /**
   * Changes the course. Orders keep the name it had.
   *
   * @param name the name, 1 to 30 characters
   * @param sortOrder when it is served, from 0
   */
  public void change(String name, int sortOrder) {
    set(name, sortOrder);
  }

  private void set(String name, int sortOrder) {
    this.name = MenuRules.name(name, NAME_MAX);
    this.sortOrder = MenuRules.sortOrder(sortOrder);
  }

  /**
   * Removes the course.
   *
   * @param now the time
   */
  public void archive(Instant now) {
    this.archivedAt = Objects.requireNonNull(now, "now");
  }

  /**
   * The name.
   *
   * @return the name
   */
  public String getName() {
    return name;
  }

  /**
   * When it is served among the location's courses.
   *
   * @return the position, from 0
   */
  public int getSortOrder() {
    return sortOrder;
  }
}
