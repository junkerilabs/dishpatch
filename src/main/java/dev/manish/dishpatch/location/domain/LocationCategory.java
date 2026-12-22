package dev.manish.dishpatch.location.domain;

import dev.manish.dishpatch.shared.persistence.AuditedEntity;
import dev.manish.dishpatch.shared.persistence.GlobalEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * A category platform operators keep to classify locations, such as "Pizza" (KAN-160). Archived
 * categories keep their assignments but are hidden from the public list and cannot be assigned.
 */
@Entity
@GlobalEntity("categories are shared by every tenant; operators manage them")
@Table(name = "location_categories")
public class LocationCategory extends AuditedEntity {

  /** The most categories the platform may have, archived ones included. */
  public static final int MAX_CATEGORIES = 200;

  /** The most categories one location may be in. */
  public static final int MAX_PER_LOCATION = 10;

  @Column(nullable = false)
  private String name;

  @Column(nullable = false)
  private int position;

  private Instant archivedAt;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected LocationCategory() {}

  /**
   * A new category.
   *
   * @param name its name, unique whatever its case
   * @param position where it sorts, lowest first
   */
  public LocationCategory(String name, int position) {
    applyName(name);
    applyPosition(position);
  }

  /**
   * Renames the category.
   *
   * @param name the new name
   */
  public void rename(String name) {
    applyName(name);
  }

  /**
   * Moves the category in the list.
   *
   * @param position where it sorts, lowest first
   */
  public void moveTo(int position) {
    applyPosition(position);
  }

  // The constructor sets fields through these private methods: Hibernate proxies override the
  // public ones, so a constructor must not call them.
  private void applyName(String name) {
    this.name = Objects.requireNonNull(name, "name").strip();
  }

  private void applyPosition(int position) {
    if (position < 0) {
      throw new IllegalArgumentException("position must not be negative");
    }
    this.position = position;
  }

  /**
   * Archives the category; archiving an archived one changes nothing.
   *
   * @param at when
   */
  public void archive(Instant at) {
    if (archivedAt == null) {
      archivedAt = Objects.requireNonNull(at, "at");
    }
  }

  /**
   * The category's name.
   *
   * @return the name
   */
  public String getName() {
    return name;
  }

  /**
   * Where the category sorts.
   *
   * @return its position, lowest first
   */
  public int getPosition() {
    return position;
  }

  /**
   * When the category was archived.
   *
   * @return the moment, or empty while it is in use
   */
  public Optional<Instant> getArchivedAt() {
    return Optional.ofNullable(archivedAt);
  }

  /**
   * The version for optimistic locking.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }
}
