package dev.manish.dishpatch.notification.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.util.Objects;

/**
 * The link in one offer email that stops them without signing in (KAN-514). The links of earlier
 * emails keep working. Only the token's hash is kept.
 */
@Entity
@Table(name = "offer_stop_links")
public class OfferStopLink extends TenantOwnedEntity {

  @Column(nullable = false)
  private String email;

  @Column(nullable = false, updatable = false)
  private String tokenHash;

  /** For Hibernate, which creates instances when it loads rows. */
  protected OfferStopLink() {}

  /**
   * A new link.
   *
   * @param email the address the email goes to, in lower case
   * @param tokenHash the SHA-256 hash of the link's token
   */
  public OfferStopLink(String email, String tokenHash) {
    this.email = Objects.requireNonNull(email, "email");
    this.tokenHash = Objects.requireNonNull(tokenHash, "tokenHash");
  }

  /**
   * Whose offers the link stops.
   *
   * @return the address
   */
  public String getEmail() {
    return email;
  }
}
