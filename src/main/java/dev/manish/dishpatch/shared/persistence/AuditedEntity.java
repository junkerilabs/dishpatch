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
 * updates behave the same. Hibernate never writes them and reads them back after each insert or
 * update.
 */
@MappedSuperclass
public abstract class AuditedEntity {

  @Id
  @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
  private UUID id;

  @Generated
  @Column(name = "created_at")
  private Instant createdAt;

  @Generated
  @Column(name = "updated_at")
  private Instant updatedAt;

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
