package dev.manish.dishpatch.order.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.util.Objects;
import java.util.UUID;

/**
 * One link that opens a guest's order (KAN-208). Each email about the order gets its own, and the
 * earlier ones keep working until the order's links run out. Only the token's hash is kept.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "guest_order_links")
public class GuestOrderLink extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID orderId;

  @Column(nullable = false, updatable = false)
  private String tokenHash;

  /** For Hibernate, which creates instances when it loads rows. */
  protected GuestOrderLink() {}

  private GuestOrderLink(UUID orderId, String tokenHash) {
    this.orderId = Objects.requireNonNull(orderId, "orderId");
    this.tokenHash = Objects.requireNonNull(tokenHash, "tokenHash");
  }

  /**
   * A new link to a guest's order.
   *
   * @param orderId the order
   * @param tokenHash the SHA-256 hash of the link's token
   * @return the link, to be saved in the order's tenant
   */
  public static GuestOrderLink of(UUID orderId, String tokenHash) {
    return new GuestOrderLink(orderId, tokenHash);
  }

  /**
   * The order the link opens.
   *
   * @return the order id
   */
  public UUID getOrderId() {
    return orderId;
  }
}
