package dev.manish.dishpatch.platform.domain;

import dev.manish.dishpatch.shared.persistence.AuditedEntity;
import dev.manish.dishpatch.shared.persistence.GlobalEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * A design change a restaurant's owner asked Dishpatch for (KAN-312). It is open until an operator
 * marks it done.
 *
 * <p>Operators read every restaurant's requests in one list, so the row is not filtered by tenant:
 * every query for one restaurant names its tenant.
 */
@Entity
@GlobalEntity("operators work through every tenant's requests in one list")
@Table(name = "design_requests")
public class DesignRequest extends AuditedEntity {

  /** The most characters a note may have. */
  public static final int MAX_NOTE_LENGTH = 2000;

  /** The most requests one tenant may have open at once. */
  public static final int MAX_OPEN_PER_TENANT = 10;

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "tenant_id", nullable = false, updatable = false)
  private Tenant tenant;

  @Column(nullable = false, updatable = false)
  private String note;

  @Column(nullable = false, updatable = false)
  private String sentBy;

  private Instant doneAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected DesignRequest() {}

  /**
   * Opens a request.
   *
   * @param tenant the restaurant
   * @param note what the owner asks for
   * @param sentBy the owner's name
   */
  public DesignRequest(Tenant tenant, String note, String sentBy) {
    this.tenant = Objects.requireNonNull(tenant, "tenant");
    this.note = Objects.requireNonNull(note, "note").strip();
    this.sentBy = Objects.requireNonNull(sentBy, "sentBy");
    if (this.note.isEmpty() || this.note.length() > MAX_NOTE_LENGTH) {
      throw new IllegalArgumentException(
          "note must have 1 to %d characters".formatted(MAX_NOTE_LENGTH));
    }
  }

  /**
   * Marks the request done, unless it already is.
   *
   * @param when the time of the change
   * @return {@code false} when it was already done, which keeps its first time
   */
  public boolean markDone(Instant when) {
    Objects.requireNonNull(when, "when");
    if (doneAt != null) {
      return false;
    }
    doneAt = when;
    return true;
  }

  /**
   * The restaurant that asked.
   *
   * @return the tenant
   */
  public Tenant getTenant() {
    return tenant;
  }

  /**
   * What the owner asked for.
   *
   * @return the note
   */
  public String getNote() {
    return note;
  }

  /**
   * Who sent it.
   *
   * @return the owner's name when they sent it
   */
  public String getSentBy() {
    return sentBy;
  }

  /**
   * When an operator marked it done.
   *
   * @return the time, or empty while it is open
   */
  public Optional<Instant> getDoneAt() {
    return Optional.ofNullable(doneAt);
  }

  /**
   * Whether it is open or done.
   *
   * @return the status
   */
  public DesignRequestStatus getStatus() {
    return doneAt == null ? DesignRequestStatus.OPEN : DesignRequestStatus.DONE;
  }
}
