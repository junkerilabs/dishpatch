package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * A location's Stripe connected account (KAN-214, ADR 0019). Only the account id is kept, with a
 * copy of the status Stripe last reported; Stripe is always the source of that status, never the
 * customer's return from onboarding.
 */
@Entity
@Table(name = "payment_accounts")
public class PaymentAccount extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private IntegrationProvider provider;

  @Column(nullable = false, updatable = false)
  private String externalId;

  @Column(nullable = false)
  private boolean chargesEnabled;

  @Column(nullable = false)
  private boolean payoutsEnabled;

  @Column(nullable = false)
  private boolean detailsSubmitted;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(nullable = false)
  private List<String> requirementsDue = new ArrayList<>();

  private Instant statusAsOf;

  private Instant disconnectedAt;

  // Where the location's card readers stand, in Stripe's words; made with the first reader.
  private String terminalLocationId;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected PaymentAccount() {}

  /**
   * A location's new Stripe connected account, which can take nothing until Stripe says so.
   *
   * @param locationId the location
   * @param externalId Stripe's account id, such as {@code acct_123}
   */
  public PaymentAccount(UUID locationId, String externalId) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.provider = IntegrationProvider.STRIPE;
    this.externalId = Objects.requireNonNull(externalId, "externalId");
  }

  /**
   * Copies Stripe's report of the account, unless an equal or newer one is already here, so a late
   * or repeated report never undoes a newer one.
   *
   * @param status what Stripe reported
   * @param asOf when Stripe reported it
   * @return whether anything changed
   */
  public boolean report(AccountStatus status, Instant asOf) {
    Objects.requireNonNull(status, "status");
    Objects.requireNonNull(asOf, "asOf");
    if (statusAsOf != null && !asOf.isAfter(statusAsOf)) {
      return false;
    }
    final boolean changed = !status.equals(status());
    chargesEnabled = status.chargesEnabled();
    payoutsEnabled = status.payoutsEnabled();
    detailsSubmitted = status.detailsSubmitted();
    requirementsDue = new ArrayList<>(status.requirementsDue());
    statusAsOf = asOf;
    return changed;
  }

  /**
   * Records that the restaurant disconnected the account from Dishpatch in Stripe. The first report
   * counts; a repeated one changes nothing, and a later status report never reconnects it.
   *
   * @param at when Stripe reported it
   * @return whether the account was connected until now
   */
  public boolean disconnect(Instant at) {
    Objects.requireNonNull(at, "at");
    if (disconnectedAt != null) {
      return false;
    }
    disconnectedAt = at;
    return true;
  }

  /**
   * The status Stripe last reported.
   *
   * @return the status
   */
  public AccountStatus status() {
    return new AccountStatus(chargesEnabled, payoutsEnabled, detailsSubmitted, requirementsDue);
  }

  /**
   * Notes the place that Stripe keeps the location's card readers under (KAN-374).
   *
   * @param id Stripe's id for it
   */
  public void standsAt(String id) {
    terminalLocationId = Objects.requireNonNull(id, "id");
  }

  /**
   * The place that Stripe keeps the location's card readers under.
   *
   * @return Stripe's id for it, or empty before the first reader
   */
  public Optional<String> terminalLocationId() {
    return Optional.ofNullable(terminalLocationId);
  }

  /**
   * Whether the location can take card payments now: Stripe allows charges and the account is still
   * connected.
   *
   * @return {@code true} when cards can be charged
   */
  public boolean canCharge() {
    return chargesEnabled && disconnectedAt == null;
  }

  /**
   * The location.
   *
   * @return its id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * Stripe's id for the account.
   *
   * @return such as {@code acct_123}
   */
  public String getExternalId() {
    return externalId;
  }

  /**
   * When the account was disconnected from Dishpatch, if it was.
   *
   * @return the time, or empty
   */
  public Optional<Instant> disconnectedAt() {
    return Optional.ofNullable(disconnectedAt);
  }

  /**
   * When Stripe's status was last copied here.
   *
   * @return the time, or empty before the first report
   */
  public Optional<Instant> statusAsOf() {
    return Optional.ofNullable(statusAsOf);
  }

  /**
   * What Stripe says about a connected account.
   *
   * @param chargesEnabled whether it can take card payments
   * @param payoutsEnabled whether Stripe can pay its balance out
   * @param detailsSubmitted whether the restaurant finished onboarding
   * @param requirementsDue what Stripe still needs, by Stripe's names for it
   */
  public record AccountStatus(
      boolean chargesEnabled,
      boolean payoutsEnabled,
      boolean detailsSubmitted,
      List<String> requirementsDue) {

    /** Keeps an unchangeable copy of the requirements. */
    public AccountStatus {
      requirementsDue = List.copyOf(requirementsDue);
    }
  }
}
