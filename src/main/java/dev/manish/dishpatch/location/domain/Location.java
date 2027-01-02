package dev.manish.dishpatch.location.domain;

import dev.manish.dishpatch.pricing.FeePayer;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.annotations.BatchSize;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.OptimisticLock;
import org.hibernate.annotations.SoftDelete;
import org.hibernate.annotations.SoftDeleteType;
import org.hibernate.type.SqlTypes;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.PrecisionModel;

/**
 * One place a restaurant serves customers from, with its address, time zone, ordering rules,
 * settings and weekly hours.
 *
 * <p>Archiving is a soft delete: Hibernate sets {@code archived_at} and leaves the row out of every
 * entity query from then on, so orders that point at the location keep their reference.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "locations")
@SoftDelete(strategy = SoftDeleteType.TIMESTAMP, columnName = "archived_at")
public class Location extends TenantOwnedEntity {

  /** Builds points in WGS 84 longitude and latitude, the SRID the column is declared with. */
  private static final GeometryFactory WGS84 = new GeometryFactory(new PrecisionModel(), 4326);

  @Column(nullable = false)
  private String slug;

  @Column(nullable = false)
  private String name;

  private String description;

  @Embedded private PostalAddress address;

  @Column(nullable = false)
  private String phone;

  private String email;

  private Point point;

  @Column(nullable = false)
  private String timeZone;

  @Column(nullable = false)
  private Currency currency;

  @Column(nullable = false)
  private String orderPrefix;

  @Embedded private OrderingRules rules;

  @Column(nullable = false)
  private boolean acceptingOrders;

  @Column(nullable = false)
  private boolean autoAcceptOrders;

  @Column(nullable = false)
  private boolean cateringInquiries;

  @Column(nullable = false)
  private BigDecimal staffDiscountLimit;

  @Column(nullable = false)
  private boolean takingOffNeedsManager;

  private Instant closedUntil;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(nullable = false)
  private LocationSettings settings;

  private String termsOfService;

  private String privacyPolicy;

  private String imageUrl;

  private String imagePublicId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private FeePayer feePayer;

  private LocalDate surchargeNoticeCompletedOn;

  private BigDecimal costOfAcceptanceRate;

  private Instant surchargeAcknowledgedAt;

  private UUID surchargeAcknowledgedBy;

  // The hours own no link back: Hibernate refuses a lazy to-one link to an entity with
  // @SoftDelete, and whether it notices depends on the order it reads the entities in.
  @OneToMany(cascade = CascadeType.ALL, orphanRemoval = true)
  @JoinColumn(name = "location_id", nullable = false, updatable = false)
  // Hours live in their own table, so without this a change to the hours alone would not raise
  // the version that If-Match checks.
  @OptimisticLock(excluded = false)
  // A page of locations loads all their hours in one query instead of one query each.
  @BatchSize(size = 100)
  private List<WeeklyHours> hours = new ArrayList<>();

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected Location() {}

  /**
   * A new location in the current tenant that takes orders, with the default ordering rules and
   * settings and no hours yet, so it is closed until hours are set (BR-009).
   *
   * @param slug the URL name, unique in the tenant
   * @param name the name customers read
   * @param address the street address
   * @param phone the phone number in E.164 form
   * @param timeZone the zone its hours are in; required, with no default (BR-008)
   * @param currency the currency its prices are in
   * @param orderPrefix the text order numbers start with
   */
  public Location(
      String slug,
      String name,
      PostalAddress address,
      String phone,
      ZoneId timeZone,
      Currency currency,
      String orderPrefix) {
    this.slug = Objects.requireNonNull(slug, "slug").strip().toLowerCase(Locale.ROOT);
    this.name = Objects.requireNonNull(name, "name");
    this.address = Objects.requireNonNull(address, "address");
    this.phone = Objects.requireNonNull(phone, "phone");
    this.timeZone = Objects.requireNonNull(timeZone, "timeZone").getId();
    this.currency = Objects.requireNonNull(currency, "currency");
    this.orderPrefix = Objects.requireNonNull(orderPrefix, "orderPrefix");
    this.rules = OrderingRules.defaults();
    this.settings = LocationSettings.defaults();
    this.acceptingOrders = true;
    this.autoAcceptOrders = true;
    this.staffDiscountLimit = BigDecimal.ZERO.setScale(2);
    this.takingOffNeedsManager = true;
    this.feePayer = FeePayer.CUSTOMER_PLATFORM_FEE;
  }

  /**
   * Sets where the location is on the map, once its address is geocoded.
   *
   * @param latitude degrees north, from -90 to 90
   * @param longitude degrees east, from -180 to 180
   * @throws IllegalArgumentException when either value is out of range
   */
  public void locateAt(double latitude, double longitude) {
    if (latitude < -90 || latitude > 90 || longitude < -180 || longitude > 180) {
      throw new IllegalArgumentException("Coordinates out of range");
    }
    this.point = WGS84.createPoint(new Coordinate(longitude, latitude));
  }

  /**
   * Replaces the whole week of opening hours.
   *
   * @param windows the new windows, no two opening at the same time; an empty collection closes
   *     every day
   * @throws IllegalArgumentException when two windows open at the same time on one day
   */
  public void replaceWeeklyHours(Collection<OpeningWindow> windows) {
    if (windows.stream().map(window -> List.of(window.day(), window.opensAt())).distinct().count()
        != windows.size()) {
      throw new IllegalArgumentException("Two windows cannot open at the same time on one day");
    }
    // A window that stays keeps its row: Hibernate adds rows before it deletes any, so replacing
    // one with an equal one would break the unique key on day and open time.
    hours.removeIf(row -> windows.stream().noneMatch(row::opensWith));
    for (OpeningWindow window : windows) {
      WeeklyHours row =
          hours.stream()
              .filter(kept -> kept.opensWith(window))
              .findFirst()
              .orElseGet(() -> new WeeklyHours(window));
      row.closeAt(window.closesAt());
      // Taking it out and back marks the list as changed, so a new closing time alone raises the
      // version too.
      hours.remove(row);
      hours.add(row);
    }
  }

  /**
   * Changes the name, address, phone number and time zone. Moving the address clears the point
   * until the new address is geocoded.
   *
   * @param name the name customers read
   * @param address the street address
   * @param phone the phone number in E.164 form
   * @param timeZone the zone its hours are in
   */
  public void relocate(String name, PostalAddress address, String phone, ZoneId timeZone) {
    this.name = Objects.requireNonNull(name, "name");
    if (!Objects.requireNonNull(address, "address").equals(this.address)) {
      this.point = null;
    }
    this.address = address;
    this.phone = Objects.requireNonNull(phone, "phone");
    this.timeZone = Objects.requireNonNull(timeZone, "timeZone").getId();
  }

  /**
   * Pauses or resumes online ordering, whatever the hours.
   *
   * @param accepting false to pause
   */
  public void acceptOrders(boolean accepting) {
    this.acceptingOrders = accepting;
  }

  /**
   * Turns automatic acceptance on or off, for orders placed from now on (KAN-306). Each order keeps
   * the choice it was placed with.
   *
   * @param automatic false to leave new orders waiting for staff
   */
  public void acceptOrdersAutomatically(boolean automatic) {
    this.autoAcceptOrders = automatic;
  }

  /**
   * Turns catering inquiries on or off (KAN-300).
   *
   * @param taken whether customers may send them
   */
  public void takeCateringInquiries(boolean taken) {
    this.cateringInquiries = taken;
  }

  /**
   * How much staff may take off an order without a manager (KAN-376).
   *
   * @return the percent of the food and drink, from 0 to 100
   */
  public BigDecimal getStaffDiscountLimit() {
    return staffDiscountLimit;
  }

  /**
   * Changes how much staff may take off an order without a manager.
   *
   * @param percent the percent of the food and drink, from 0 to 100
   */
  public void limitStaffDiscounts(BigDecimal percent) {
    if (percent.signum() < 0 || percent.compareTo(BigDecimal.valueOf(100)) > 0) {
      throw new IllegalArgumentException("The limit is a percent from 0 to 100");
    }
    this.staffDiscountLimit = percent.setScale(2);
  }

  /**
   * Whether staff need a manager to take a dish off an order once the kitchen has it (KAN-508).
   *
   * @return true when they do
   */
  public boolean isTakingOffNeedsManager() {
    return takingOffNeedsManager;
  }

  /**
   * Changes whether staff need a manager to take a dish off once the kitchen has it.
   *
   * @param needed true when they do
   */
  public void askManagerToTakeOff(boolean needed) {
    this.takingOffNeedsManager = needed;
  }

  /**
   * Changes the contact details customers see.
   *
   * @param description a short text about the location, or null for none
   * @param email the contact email, or null for none; stored trimmed in lower case
   */
  public void describe(String description, String email) {
    this.description = description;
    this.email = email == null ? null : email.strip().toLowerCase(Locale.ROOT);
  }

  /**
   * Replaces the location's legal text, shown as plain text.
   *
   * @param termsOfService the terms, or null for none
   * @param privacyPolicy the privacy policy, or null for none
   */
  public void changeLegalText(String termsOfService, String privacyPolicy) {
    this.termsOfService = termsOfService;
    this.privacyPolicy = privacyPolicy;
  }

  /**
   * Closes the location early until a moment, such as the end of the day; it reopens by itself
   * then, with no job to reset it.
   *
   * @param until when the closure ends
   */
  public void closeUntil(Instant until) {
    this.closedUntil = Objects.requireNonNull(until, "until");
  }

  /**
   * Closes the location for the rest of its own day: until the next midnight in its time zone,
   * however long that day is on the days the clocks change.
   *
   * @param now the current time
   * @return when the closure ends
   */
  public Instant closeForTheRestOfTheDay(Instant now) {
    ZoneId zone = getTimeZone();
    Instant until = now.atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant();
    closeUntil(until);
    return until;
  }

  /** Ends an early closure now. */
  public void reopen() {
    this.closedUntil = null;
  }

  /**
   * Replaces the numbers pricing and checkout read.
   *
   * @param rules the new rules
   */
  public void changeOrderingRules(OrderingRules rules) {
    this.rules = Objects.requireNonNull(rules, "rules");
  }

  /**
   * Replaces the storefront and checkout options.
   *
   * @param settings the new settings
   */
  public void changeSettings(LocationSettings settings) {
    this.settings = Objects.requireNonNull(settings, "settings");
  }

  /**
   * The URL name.
   *
   * @return the slug, unique in the tenant
   */
  public String getSlug() {
    return slug;
  }

  /**
   * The name customers read.
   *
   * @return the name
   */
  public String getName() {
    return name;
  }

  /**
   * A short text about the location.
   *
   * @return the description, or empty when there is none
   */
  public Optional<String> getDescription() {
    return Optional.ofNullable(description);
  }

  /**
   * The street address.
   *
   * @return the address
   */
  public PostalAddress getAddress() {
    return address;
  }

  /**
   * The phone number customers call.
   *
   * @return the number in E.164 form
   */
  public String getPhone() {
    return phone;
  }

  /**
   * The email customers write to.
   *
   * @return the email, or empty when there is none
   */
  public Optional<String> getEmail() {
    return Optional.ofNullable(email);
  }

  /**
   * Where the location is on the map.
   *
   * @return the point in WGS 84 (x is longitude, y is latitude), or empty before geocoding
   */
  public Optional<Point> getPoint() {
    return Optional.ofNullable(point);
  }

  /**
   * The zone the hours and dates of this location are in.
   *
   * @return the IANA zone
   */
  public ZoneId getTimeZone() {
    return ZoneId.of(timeZone);
  }

  /**
   * The currency prices are in.
   *
   * @return the currency
   */
  public Currency getCurrency() {
    return currency;
  }

  /**
   * The text order numbers start with.
   *
   * @return the prefix
   */
  public String getOrderPrefix() {
    return orderPrefix;
  }

  /**
   * The numbers pricing and checkout read.
   *
   * @return the rules
   */
  public OrderingRules getOrderingRules() {
    return rules;
  }

  /**
   * Whether the location takes online orders at all, whatever its hours.
   *
   * @return false while ordering is paused
   */
  public boolean isAcceptingOrders() {
    return acceptingOrders;
  }

  /**
   * Whether new orders are accepted without staff: a card order once it is paid, any other when it
   * is placed.
   *
   * @return false when staff accept each order
   */
  public boolean isAutoAcceptOrders() {
    return autoAcceptOrders;
  }

  /**
   * Whether customers may send catering inquiries.
   *
   * @return false until the location turns them on
   */
  public boolean isCateringInquiries() {
    return cateringInquiries;
  }

  /**
   * Until when the location is closed early, such as for the rest of the day.
   *
   * @return the end of the closure, or empty when there is none
   */
  public Optional<Instant> getClosedUntil() {
    return Optional.ofNullable(closedUntil);
  }

  /**
   * The storefront and checkout options.
   *
   * @return the settings
   */
  public LocationSettings getSettings() {
    return settings;
  }

  /**
   * The location's terms of service, in plain text.
   *
   * @return the terms, or empty when there are none
   */
  public Optional<String> getTermsOfService() {
    return Optional.ofNullable(termsOfService);
  }

  /**
   * The location's privacy policy, in plain text.
   *
   * @return the policy, or empty when there is none
   */
  public Optional<String> getPrivacyPolicy() {
    return Optional.ofNullable(privacyPolicy);
  }

  /**
   * The weekly opening hours.
   *
   * @return the windows by day and open time; a day with none is closed
   */
  public List<OpeningWindow> getWeeklyHours() {
    return hours.stream()
        .map(WeeklyHours::window)
        .sorted(Comparator.comparing(OpeningWindow::day).thenComparing(OpeningWindow::opensAt))
        .toList();
  }

  /**
   * Who pays the fees on the location's online card orders (KAN-221). Only a platform operator
   * changes it; each order keeps the choice it was placed with.
   *
   * @return the fee payer, the customer paying the Dishpatch fee unless an operator chose another
   */
  public FeePayer getFeePayer() {
    return feePayer;
  }

  /**
   * Changes who pays the fees, for orders placed from now on. Only the platform operator's fee
   * setting calls this; staff routes never do.
   *
   * @param feePayer the new fee payer
   */
  public void changeFeePayer(FeePayer feePayer) {
    this.feePayer = Objects.requireNonNull(feePayer, "feePayer");
  }

  /**
   * The credit card surcharge settings (KAN-238): when the processor and card networks were
   * notified, and the restaurant's documented cost of acceptance.
   *
   * @return the settings
   */
  public SurchargeSetup getSurchargeSetup() {
    return new SurchargeSetup(
        Optional.ofNullable(surchargeNoticeCompletedOn),
        Optional.ofNullable(costOfAcceptanceRate),
        Optional.ofNullable(surchargeAcknowledgedAt),
        Optional.ofNullable(surchargeAcknowledgedBy));
  }

  /**
   * Records what a platform operator confirmed before option 3 can be set: the date the processor
   * and card-network notice or registration was completed, and the restaurant's cost of acceptance.
   * A changed cost of acceptance changes the gap the owner acknowledged, so it clears the
   * acknowledgement.
   *
   * @param noticeCompletedOn the date, or null when not done yet
   * @param costOfAcceptance the cost of acceptance as a fraction, or null when not documented
   */
  public void recordSurchargeNotice(LocalDate noticeCompletedOn, BigDecimal costOfAcceptance) {
    if (costOfAcceptance != null
        && (costOfAcceptance.signum() < 0 || costOfAcceptance.compareTo(BigDecimal.ONE) >= 0)) {
      throw new IllegalArgumentException("A cost of acceptance must be from 0 up to 1");
    }
    boolean costChanged =
        costOfAcceptance == null
            ? costOfAcceptanceRate != null
            : costOfAcceptanceRate == null || costOfAcceptanceRate.compareTo(costOfAcceptance) != 0;
    if (costChanged) {
      // The owner acknowledged the gap this cost of acceptance left them, so a new one needs a new
      // acknowledgement.
      surchargeAcknowledgedAt = null;
      surchargeAcknowledgedBy = null;
    }
    this.surchargeNoticeCompletedOn = noticeCompletedOn;
    this.costOfAcceptanceRate = costOfAcceptance;
  }

  /**
   * Records that the owner acknowledged what option 3 leaves the restaurant to cover.
   *
   * @param ownerId the owner
   * @param at when
   */
  public void acknowledgeSurchargeGap(UUID ownerId, Instant at) {
    this.surchargeAcknowledgedBy = Objects.requireNonNull(ownerId, "ownerId");
    this.surchargeAcknowledgedAt = Objects.requireNonNull(at, "at");
  }

  /**
   * A location's credit card surcharge settings (KAN-238).
   *
   * @param noticeCompletedOn when the processor and card-network notice was completed
   * @param costOfAcceptance the restaurant's documented cost of acceptance, as a fraction
   * @param acknowledgedAt when the owner acknowledged the gap the restaurant covers
   * @param acknowledgedBy which owner acknowledged it
   */
  public record SurchargeSetup(
      Optional<LocalDate> noticeCompletedOn,
      Optional<BigDecimal> costOfAcceptance,
      Optional<Instant> acknowledgedAt,
      Optional<UUID> acknowledgedBy) {}

  /**
   * The version If-Match compares.
   *
   * @return the row version
   */
  public long getVersion() {
    return version;
  }

  /**
   * The location's photo.
   *
   * @return the {@code https} address, or empty when it has none
   */
  public Optional<String> getImageUrl() {
    return Optional.ofNullable(imageUrl);
  }

  /**
   * Shows a new photo.
   *
   * @param publicId the photo's id in the image store
   * @param url the {@code https} address it is served at
   * @return the id of the photo it replaces, to delete; empty when there was none
   */
  public Optional<String> changeImage(String publicId, String url) {
    Optional<String> replaced = Optional.ofNullable(imagePublicId);
    this.imagePublicId = Objects.requireNonNull(publicId, "publicId");
    this.imageUrl = Objects.requireNonNull(url, "url");
    return replaced.filter(previous -> !previous.equals(publicId));
  }

  /**
   * Stops showing a photo.
   *
   * @return the id of the photo removed, to delete; empty when there was none
   */
  public Optional<String> removeImage() {
    Optional<String> removed = Optional.ofNullable(imagePublicId);
    this.imagePublicId = null;
    this.imageUrl = null;
    return removed;
  }
}
