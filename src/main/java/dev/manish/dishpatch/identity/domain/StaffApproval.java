package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import dev.manish.dishpatch.shared.security.ApprovedAction;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** A manager's leave for one person to do one thing once (KAN-363). It names both people. */
@Entity
@Table(name = "staff_approvals")
public class StaffApproval extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID deviceId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private ApprovedAction action;

  @Column(updatable = false)
  private @Nullable UUID orderId;

  @Column(nullable = false, updatable = false)
  private UUID requestedBy;

  @Column(nullable = false, updatable = false)
  private UUID approvedBy;

  @Column(nullable = false, updatable = false)
  private Instant expiresAt;

  private @Nullable Instant usedAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected StaffApproval() {}

  /**
   * A new approval.
   *
   * @param request what is approved, for whom and on which device
   * @param approvedBy the manager or owner
   * @param expiresAt when it stops working unused
   */
  public StaffApproval(Request request, UUID approvedBy, Instant expiresAt) {
    this.deviceId = request.deviceId();
    this.action = request.action();
    this.orderId = request.orderId().orElse(null);
    this.requestedBy = request.requestedBy();
    this.approvedBy = Objects.requireNonNull(approvedBy, "approvedBy");
    this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
  }

  /**
   * The till it was given on.
   *
   * @return the device id
   */
  public UUID getDeviceId() {
    return deviceId;
  }

  /**
   * The manager or owner who gave it.
   *
   * @return the user id
   */
  public UUID getApprovedBy() {
    return approvedBy;
  }

  /**
   * When it stops working unused.
   *
   * @return the time
   */
  public Instant getExpiresAt() {
    return expiresAt;
  }

  /**
   * Uses the approval up, when it allows this.
   *
   * @param wanted what the person is doing
   * @param aboutOrder the order it is about, or empty
   * @param person who is doing it
   * @param now the time
   * @return true when it allowed it and is now used
   */
  public boolean use(ApprovedAction wanted, Optional<UUID> aboutOrder, UUID person, Instant now) {
    if (action != wanted
        || !aboutOrder.equals(Optional.ofNullable(orderId))
        || !requestedBy.equals(person)
        || usedAt != null
        || !now.isBefore(expiresAt)) {
      return false;
    }
    usedAt = now;
    return true;
  }

  /**
   * What a manager is asked to approve.
   *
   * @param action what the person wants to do
   * @param orderId the order it is about, or empty
   * @param requestedBy the person
   * @param deviceId the till they are on
   */
  public record Request(
      ApprovedAction action, Optional<UUID> orderId, UUID requestedBy, UUID deviceId) {}
}
