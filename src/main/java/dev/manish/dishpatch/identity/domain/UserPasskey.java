package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** A person's passkey for one website (KAN-190): the public half, and how it was last used. */
@Entity
@Table(name = "user_passkeys")
public class UserPasskey extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID userId;

  @Column(nullable = false)
  private String label;

  @Column(nullable = false, updatable = false)
  private String site;

  @Column(nullable = false, updatable = false)
  private byte[] credentialId;

  @Column(nullable = false, updatable = false)
  private byte[] publicKey;

  @Column(nullable = false, updatable = false)
  private byte[] attestationObject;

  @Column(name = "client_data_json", nullable = false, updatable = false)
  private byte[] clientDataJson;

  @Column(nullable = false)
  private long signatureCount;

  @Column(nullable = false, updatable = false)
  private String transports;

  @Column(nullable = false)
  private boolean userVerified;

  @Column(nullable = false, updatable = false)
  private boolean backupEligible;

  @Column(nullable = false)
  private boolean backedUp;

  private Instant lastUsedAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected UserPasskey() {}

  /**
   * A new passkey.
   *
   * @param userId whose it is
   * @param label the name they gave it
   * @param site the website host it works on
   * @param credential what the browser registered
   * @param use its state at registration
   */
  public UserPasskey(UUID userId, String label, String site, Credential credential, Use use) {
    this.userId = Objects.requireNonNull(userId, "userId");
    this.label = Objects.requireNonNull(label, "label");
    this.site = Objects.requireNonNull(site, "site");
    this.credentialId = credential.id().clone();
    this.publicKey = credential.publicKey().clone();
    this.attestationObject = credential.attestationObject().clone();
    this.clientDataJson = credential.clientDataJson().clone();
    this.transports = credential.transports();
    this.backupEligible = credential.backupEligible();
    apply(use);
  }

  /**
   * Records a sign-in with this passkey.
   *
   * @param use the state the device reported
   * @param now the time
   * @return false when the device's counter did not move forward, the sign of a copied key; the
   *     sign-in must then be refused. Synced passkeys always report zero and are fine.
   */
  public boolean recordUse(Use use, Instant now) {
    if ((use.signatureCount() != 0 || signatureCount != 0)
        && use.signatureCount() <= signatureCount) {
      return false;
    }
    apply(use);
    this.lastUsedAt = Objects.requireNonNull(now, "now");
    return true;
  }

  private void apply(Use use) {
    this.signatureCount = use.signatureCount();
    this.userVerified = use.userVerified();
    this.backedUp = use.backedUp();
  }

  /**
   * Whose passkey it is.
   *
   * @return the user id
   */
  public UUID getUserId() {
    return userId;
  }

  /**
   * The name the person gave it.
   *
   * @return the label
   */
  public String getLabel() {
    return label;
  }

  /**
   * The website host it works on.
   *
   * @return the host
   */
  public String getSite() {
    return site;
  }

  /**
   * What the browser registered.
   *
   * @return the credential
   */
  public Credential getCredential() {
    return new Credential(
        credentialId.clone(),
        publicKey.clone(),
        attestationObject.clone(),
        clientDataJson.clone(),
        transports,
        backupEligible);
  }

  /**
   * Its state when it was last used.
   *
   * @return the state
   */
  public Use getLastUse() {
    return new Use(signatureCount, userVerified, backedUp);
  }

  /**
   * When the person last signed in with it.
   *
   * @return the time, or empty before the first use
   */
  public Optional<Instant> getLastUsedAt() {
    return Optional.ofNullable(lastUsedAt);
  }

  /**
   * What a browser registers, all of it public.
   *
   * @param id the credential id
   * @param publicKey the public key, COSE encoded
   * @param attestationObject what the device signed at registration
   * @param clientDataJson what the browser said at registration
   * @param transports how the browser can reach the device, comma separated
   * @param backupEligible whether the passkey can sync between devices
   */
  @SuppressWarnings("ArrayRecordComponent") // Only carries the bytes; nobody compares two of them.
  public record Credential(
      byte[] id,
      byte[] publicKey,
      byte[] attestationObject,
      byte[] clientDataJson,
      String transports,
      boolean backupEligible) {}

  /**
   * What a device reports each time a passkey is used.
   *
   * @param signatureCount its counter, or zero when it keeps none
   * @param userVerified whether it checked a fingerprint, face or PIN
   * @param backedUp whether the passkey is synced now
   */
  public record Use(long signatureCount, boolean userVerified, boolean backedUp) {}
}
