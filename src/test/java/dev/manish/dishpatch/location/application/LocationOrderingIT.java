package dev.manish.dishpatch.location.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.BDDMockito.given;

import dev.manish.dishpatch.location.LocationOrdering;
import dev.manish.dishpatch.location.LocationOrdering.Charges;
import dev.manish.dishpatch.location.LocationOrdering.DeliveryCheck;
import dev.manish.dishpatch.location.LocationOrdering.DeliveryRefusal;
import dev.manish.dishpatch.location.LocationOrdering.OrderingStatus;
import dev.manish.dishpatch.location.LocationOrdering.PickupCheck;
import dev.manish.dishpatch.location.LocationOrdering.ZoneTerms;
import dev.manish.dishpatch.location.LocationProfiles.Address;
import dev.manish.dishpatch.location.domain.Coordinates;
import dev.manish.dishpatch.location.domain.DeliveryZone;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationSettings;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.GoogleGeocoding;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestPaymentAccounts;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Currency;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

/** What the ordering modules ask a location, against Postgres. */
@SpringBootTest(properties = "dishpatch.location.maps.server-key=test-server-key")
@Import(PostgresContainerConfiguration.class)
class LocationOrderingIT {

  private static final double LAT = 40.758;
  private static final double LNG = -73.985;

  @Autowired private LocationOrdering ordering;
  @Autowired private DeliveryZones zones;
  @Autowired private LocationRepository locations;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TransactionTemplate transaction;
  @Autowired private DataSource dataSource;

  @MockitoBean private GoogleGeocoding google;

  private TwoTenants tenants;

  @BeforeEach
  void setUp() {
    tenants =
        TwoTenants.create(
            tenantRepository, "order-" + UUID.randomUUID().toString().substring(0, 8));
  }

  @Test
  void status_openAllWeek_takesOrdersNow() {
    UUID id = location(null);
    Instant now = Instant.now();

    OrderingStatus status =
        TwoTenants.as(tenants.owner(), () -> ordering.status(id, now)).orElseThrow();

    assertThat(status.takesOrders()).isTrue();
    assertThat(status.nextOpening()).isNull();
  }

  @Test
  void status_closedUntilLater_saysWhenItOpensAgain() {
    Instant until = Instant.now().plus(2, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
    UUID id = location(until);

    OrderingStatus status =
        TwoTenants.as(tenants.owner(), () -> ordering.status(id, Instant.now())).orElseThrow();

    assertThat(status.takesOrders()).isFalse();
    assertThat(status.nextOpening()).isEqualTo(until);
  }

  @Test
  void status_unknownOrOtherRestaurantsLocation_isEmpty() {
    UUID id = location(null);

    assertThat(TwoTenants.as(tenants.other(), () -> ordering.status(id, Instant.now()))).isEmpty();
    assertThat(
            TwoTenants.as(tenants.owner(), () -> ordering.status(UUID.randomUUID(), Instant.now())))
        .isEmpty();
  }

  @Test
  void checkDelivery_insideZone_quotesItsTerms() {
    UUID id = location(null);
    offerDelivery(id);
    TwoTenants.as(
        tenants.owner(),
        () ->
            zones.create(
                id,
                DeliveryZone.Shape.radius(5000),
                new DeliveryZone.Terms("Wide", new BigDecimal("6.00"), BigDecimal.ZERO)));
    TwoTenants.as(
        tenants.owner(),
        () ->
            zones.create(
                id,
                DeliveryZone.Shape.radius(1000),
                new DeliveryZone.Terms("Nearby", new BigDecimal("3.50"), new BigDecimal("20.00"))));
    given(google.lookUp("1501 broadway, new york, ny 10036, us"))
        .willReturn(Optional.of(new Coordinates(LAT, LNG)));

    DeliveryCheck near = TwoTenants.as(tenants.owner(), () -> ordering.checkDelivery(id, LAT, LNG));
    DeliveryCheck byAddress =
        TwoTenants.as(
            tenants.owner(),
            () ->
                ordering.checkDelivery(
                    id, new Address("1501 Broadway", "", "New York", "NY", "10036", "US")));
    DeliveryCheck far =
        TwoTenants.as(tenants.owner(), () -> ordering.checkDelivery(id, 40.700, -73.900));

    assertThat(near.deliverable()).isTrue();
    assertThat(near.refusal()).isNull();
    // Both zones cover the place; the cheapest comes first (KAN-281).
    assertThat(near.zones())
        .extracting(ZoneTerms::zoneName, ZoneTerms::deliveryFee, ZoneTerms::minOrderAmount)
        .containsExactly(
            tuple("Nearby", Money.of("3.50", "USD"), Money.of("20.00", "USD")),
            tuple("Wide", Money.of("6.00", "USD"), Money.of("0.00", "USD")));
    assertThat(byAddress).isEqualTo(near);
    assertThat(far.deliverable()).isFalse();
    assertThat(far.refusal()).isEqualTo(DeliveryRefusal.OUTSIDE_DELIVERY_ZONES);
  }

  @Test
  void checkDelivery_locationWithoutDelivery_saysSo() {
    UUID id = location(null);

    DeliveryCheck check =
        TwoTenants.as(tenants.owner(), () -> ordering.checkDelivery(id, LAT, LNG));

    assertThat(check.deliverable()).isFalse();
    assertThat(check.refusal()).isEqualTo(DeliveryRefusal.DELIVERY_NOT_OFFERED);
  }

  @Test
  void checkPickup_usesThePickupMinimumOrFallsBackToTheGeneralOne() {
    UUID general = location(null);
    UUID own = location(null);
    JdbcClient jdbc = JdbcClient.create(dataSource);
    jdbc.sql("update locations set min_order_amount = 12.00 where id in (?, ?)")
        .params(general, own)
        .update();
    jdbc.sql(
            "update locations set pickup_min_order_amount = 8.00, accepts_pickup = false where id ="
                + " ?")
        .params(own)
        .update();

    PickupCheck fallback = TwoTenants.as(tenants.owner(), () -> ordering.checkPickup(general));
    PickupCheck pickupOnly = TwoTenants.as(tenants.owner(), () -> ordering.checkPickup(own));

    assertThat(fallback).isEqualTo(new PickupCheck(true, Money.of("12.00", "USD")));
    assertThat(pickupOnly).isEqualTo(new PickupCheck(false, Money.of("8.00", "USD")));
    assertThatThrownBy(() -> TwoTenants.as(tenants.other(), () -> ordering.checkPickup(own)))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.NOT_FOUND));
  }

  @Test
  void charges_giveTheTaxRateServiceFeePrefixAndPaymentMethods() {
    UUID id = location(null);
    JdbcClient.create(dataSource)
        .sql("update locations set tax_rate = 0.08875, restaurant_fee = 1.50 where id = ?")
        .params(id)
        .update();

    // Online payment is on for a new location, but nothing can be charged without an account.
    assertThat(TwoTenants.as(tenants.owner(), () -> ordering.charges(id)).acceptsOnline())
        .isFalse();
    TestPaymentAccounts.connect(JdbcClient.create(dataSource), tenants.owner().getId(), id);
    Charges charges = TwoTenants.as(tenants.owner(), () -> ordering.charges(id));

    assertThat(charges.taxRate()).isEqualByComparingTo("0.08875");
    assertThat(charges.restaurantFee()).isEqualTo(Money.of("1.50", "USD"));
    assertThat(charges.orderPrefix()).isEqualTo("M-");
    assertThat(charges.acceptsOnline()).isTrue();
    assertThat(charges.acceptsCashOnPickup()).isFalse();
    assertThat(charges.acceptsCashOnDelivery()).isFalse();
    TwoTenants.as(
        tenants.owner(),
        () ->
            transaction.execute(status -> {
              Location location = locations.findById(id).orElseThrow();
              LocationSettings settings = location.getSettings();
              location.changeSettings(
                  new LocationSettings(
                      new LocationSettings.PaymentMethods(false, true, true),
                      settings.tips(),
                      settings.socialLinks(),
                      settings.sendOrderEmails(),
                      settings.scheduledOrders()));
              return locations.save(location);
            }));
    Charges cash = TwoTenants.as(tenants.owner(), () -> ordering.charges(id));
    assertThat(cash.acceptsOnline()).isFalse();
    assertThat(cash.acceptsCashOnPickup()).isTrue();
    assertThat(cash.acceptsCashOnDelivery()).isTrue();
    assertThatThrownBy(() -> TwoTenants.as(tenants.other(), () -> ordering.charges(id)))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.NOT_FOUND));
  }

  @Test
  void checkDelivery_otherRestaurantsLocation_isNotFound() {
    UUID id = location(null);

    assertThatThrownBy(
            () -> TwoTenants.as(tenants.other(), () -> ordering.checkDelivery(id, LAT, LNG)))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.NOT_FOUND));
  }

  private UUID location(Instant closedUntil) {
    return TwoTenants.as(
        tenants.owner(),
        () ->
            transaction.execute(status -> {
              Location location =
                  new Location(
                      "main-" + UUID.randomUUID().toString().substring(0, 8),
                      "Main Street",
                      new PostalAddress("1 Main St", null, "New York", "NY", "10036", "US"),
                      "+12125550123",
                      ZoneId.of("America/New_York"),
                      Currency.getInstance("USD"),
                      "M-");
              location.locateAt(LAT, LNG);
              location.replaceWeeklyHours(
                  Arrays.stream(DayOfWeek.values())
                      .map(day -> new OpeningWindow(day, LocalTime.MIDNIGHT, LocalTime.MIDNIGHT))
                      .toList());
              if (closedUntil != null) {
                location.closeUntil(closedUntil);
              }
              return locations.save(location).getId();
            }));
  }

  private void offerDelivery(UUID id) {
    JdbcClient.create(dataSource)
        .sql("update locations set accepts_delivery = true where id = ?")
        .params(id)
        .update();
  }
}
