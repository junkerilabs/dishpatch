package dev.manish.dishpatch.shared.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Id;
import jakarta.persistence.MappedSuperclass;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.Generated;
import org.hibernate.annotations.UuidGenerator;

/**
 * The columns every table has (ADR 0011), mapped once: a UUIDv7 primary key and the audit times.
 *
 * <p>PostgreSQL 17 has no UUIDv7 function, so Hibernate generates the id when the entity is first
 * saved. The audit times belong to the database: the column default sets {@code created_at} and the
 * shared {@code set_updated_at()} trigger refreshes {@code updated_at}, so JPA and plain SQL
 * updates behave the same. Hibernate never writes them and reads them back after the insert only:
 * asking it to read them back after an update too adds a RETURNING clause that stops it from
 * reporting a stale {@code @Version} as an optimistic-locking failure. So after an update, {@code
 * updatedAt} keeps its earlier value until the entity is loaded again.
 *
 * <p>The fields have no initializers because Hibernate sets them; the {@code skipcq} notes tell
 * DeepSource so.
 */
@MappedSuperclass
public abstract class AuditedEntity {

  @Id
  @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
  private UUID id; // skipcq: JAVA-E1065 set by Hibernate on first save

  // A row that is inserted and changed in one flush has no time to write back yet.
  @Generated
  @Column(name = "created_at", updatable = false)
  private Instant createdAt; // skipcq: JAVA-E1065 read back by Hibernate after the insert

  @Generated
  @Column(name = "updated_at")
  private Instant updatedAt; // skipcq: JAVA-E1065 read back by Hibernate after the insert

  /** For subclasses and for Hibernate, which creates instances when it loads rows. */
  protected AuditedEntity() {}

  /**
   * The primary key.
   *
   * @return the id, assigned when the entity is first saved
   */
  public UUID getId() {
    return id;
  }

  /**
   * When the row was inserted.
   *
   * @return the database's insert time, read back once the insert is flushed
   */
  public Instant getCreatedAt() {
    return createdAt;
  }

  /**
   * When the row last changed.
   *
   * @return the database's time of the last change as of when the entity was inserted or loaded
   */
  public Instant getUpdatedAt() {
    return updatedAt;
  }
}
