package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The time a till's cash drawer is in use, from the cash staff put in it until they count it
 * (KAN-377). A till has at most one open session, and cash goes in and out only during one
 * (KAN-375).
 */
@Entity
@Table(name = "drawer_sessions")
public class DrawerSession extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false, updatable = false)
  private UUID deviceId;

  @Column(nullable = false, updatable = false)
  private String currency;

  @Column(nullable = false, updatable = false)
  private BigDecimal openingFloat;

  @Column(nullable = false, updatable = false)
  private UUID openedBy;

  @Column(nullable = false, updatable = false)
  private Instant openedAt;

  private Instant closedAt;

  private UUID closedBy;

  private UUID closeApprovedBy;

  private BigDecimal counted;

  private BigDecimal expected;

  @Embedded private DrawerFigures figures;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate. */
  protected DrawerSession() {}

  /**
   * Opens a till's drawer.
   *
   * @param locationId the till's location
   * @param deviceId the till
   * @param openingFloat the cash put in it
   * @param openedBy the staff member
   * @param openedAt when
   */
  public DrawerSession(
      UUID locationId, UUID deviceId, Money openingFloat, UUID openedBy, Instant openedAt) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.deviceId = Objects.requireNonNull(deviceId, "deviceId");
    if (openingFloat.isNegative()) {
      throw new IllegalArgumentException("A drawer opens with no less than nothing");
    }
    this.openingFloat = openingFloat.amount();
    this.currency = openingFloat.currency().getCurrencyCode();
    this.openedBy = Objects.requireNonNull(openedBy, "openedBy");
    this.openedAt = Objects.requireNonNull(openedAt, "openedAt");
  }

  /**
   * The till's location.
   *
   * @return the location id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * The till.
   *
   * @return the paired device
   */
  public UUID getDeviceId() {
    return deviceId;
  }

  /**
   * The cash put in the drawer at the start.
   *
   * @return the amount
   */
  public Money getOpeningFloat() {
    return money(openingFloat);
  }

  /**
   * Who opened it.
   *
   * @return the staff member's user id
   */
  public UUID getOpenedBy() {
    return openedBy;
  }

  /**
   * When it was opened.
   *
   * @return the time
   */
  public Instant getOpenedAt() {
    return openedAt;
  }

  /**
   * When it was closed.
   *
   * @return the time, or empty while it is open
   */
  public Optional<Instant> getClosedAt() {
    return Optional.ofNullable(closedAt);
  }

  /**
   * Closes the drawer with the cash counted in it, and keeps what the session came to.
   *
   * @param cash the cash counted
   * @param at when
   * @param by who counted it
   * @param approvedBy the manager or owner who approved it, or null when one counted it
   * @param cameTo what happened during the session
   * @param giftCardCash the cash that gift cards brought in, less what was paid out for them
   */
  public void close(
      BigDecimal cash,
      Instant at,
      UUID by,
      UUID approvedBy,
      DrawerFigures cameTo,
      BigDecimal giftCardCash) {
    if (closedAt != null) {
      throw new IllegalStateException("The drawer is closed already");
    }
    this.counted = Objects.requireNonNull(cash, "cash");
    this.closedAt = Objects.requireNonNull(at, "at");
    this.closedBy = Objects.requireNonNull(by, "by");
    this.closeApprovedBy = approvedBy;
    this.expected = openingFloat.add(cameTo.change()).add(giftCardCash);
    this.figures = cameTo;
  }

  /**
   * Opens the drawer again after a mistake (KAN-498), so that it can be used and counted once more.
   * What it came to until now is worked out again when it is closed.
   *
   * @param reopening who does it and why
   * @return the count that no longer stands, to keep
   */
  public DrawerRecount reopen(DrawerRecount.Reopening reopening) {
    if (closedAt == null) {
      throw new IllegalStateException("The drawer is open");
    }
    final DrawerRecount before = new DrawerRecount(this, reopening);
    counted = null;
    closedAt = null;
    closedBy = null;
    closeApprovedBy = null;
    expected = null;
    figures = null;
    return before;
  }

  /**
   * Who counted the cash.
   *
   * @return the staff member's user id, or empty while the drawer is open
   */
  public Optional<UUID> getClosedBy() {
    return Optional.ofNullable(closedBy);
  }

  /**
   * Who approved closing it.
   *
   * @return the manager or owner, or empty when none had to
   */
  public Optional<UUID> getCloseApprovedBy() {
    return Optional.ofNullable(closeApprovedBy);
  }

  /**
   * The cash counted at the end.
   *
   * @return the amount, or empty while the drawer is open
   */
  public Optional<Money> getCounted() {
    return Optional.ofNullable(counted).map(this::money);
  }

  /**
   * The cash that should have been there at the end.
   *
   * @return the amount, or empty while the drawer is open
   */
  public Optional<Money> getExpected() {
    return Optional.ofNullable(expected).map(this::money);
  }

  /**
   * What the session came to, as kept when it was closed.
   *
   * @return the figures, or empty while the drawer is open
   */
  public Optional<DrawerFigures> getFigures() {
    return Optional.ofNullable(figures);
  }

  /**
   * An amount in the session's currency.
   *
   * @param amount the amount
   * @return the money
   */
  public Money money(BigDecimal amount) {
    return new Money(amount, Currency.getInstance(currency));
  }
}
