package dev.manish.dishpatch.location.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationSettings;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.location.domain.OrderingRules;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.domain.SpecialHours;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Maps locations, weekly hours and special hours against the real schema. Each step runs in its own
 * committed transaction for a bound tenant, as application code does.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class LocationRepositoriesIT {

  private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

  @Autowired private LocationRepository locations;
  @Autowired private SpecialHoursRepository specialHours;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TransactionTemplate transaction;
  @Autowired private DataSource dataSource;
  @Autowired private SchemaOwner schemaOwner;

  private JdbcClient jdbc;
  private TwoTenants tenants;

  @BeforeEach
  void createTenants() {
    jdbc = JdbcClient.create(dataSource);
    tenants =
        TwoTenants.create(tenantRepository, "loc-" + UUID.randomUUID().toString().substring(0, 8));
  }

  @AfterEach
  void removeTenants() {
    List<UUID> ids = List.of(tenants.owner().getId(), tenants.other().getId());
    schemaOwner
        .jdbc()
        .sql("delete from location_special_hours where tenant_id in (:ids)")
        .param("ids", ids)
        .update();
    schemaOwner
        .jdbc()
        .sql("delete from locations where tenant_id in (:ids)")
        .param("ids", ids)
        .update();
    schemaOwner.jdbc().sql("delete from tenants where id in (:ids)").param("ids", ids).update();
  }

  @Test
  void save_newLocation_storesItsDetailsDefaultsAndTenant() {
    UUID id = saveLocation("Main-Street ");

    Location found = inOwner(() -> locations.findById(id).orElseThrow());
    assertThat(found.getId().version()).isEqualTo(7);
    assertThat(found.getSlug()).isEqualTo("main-street");
    assertThat(found.getAddress()).isEqualTo(address());
    assertThat(found.getTimeZone()).isEqualTo(NEW_YORK);
    assertThat(found.getCurrency()).isEqualTo(Currency.getInstance("USD"));
    assertThat(found.getOrderingRules()).isEqualTo(OrderingRules.defaults());
    assertThat(found.getSettings()).isEqualTo(LocationSettings.defaults());
    assertThat(found.isAcceptingOrders()).isTrue();
    assertThat(found.getClosedUntil()).isEmpty();
    assertThat(found.getPoint()).isEmpty();
    assertThat(found.getWeeklyHours()).isEmpty();
    assertThat(storedTenant(id)).isEqualTo(tenants.owner().getId());
  }

  @Test
  void save_changedRulesSettingsAndPoint_roundTrip() {
    UUID id = saveLocation("main-street");
    OrderingRules rules =
        new OrderingRules(
            new BigDecimal("0.08875"),
            new BigDecimal("1.50"),
            new BigDecimal("4.99"),
            new BigDecimal("10.00"),
            null,
            new BigDecimal("20.00"),
            25,
            15,
            null,
            45,
            true,
            true);
    LocationSettings settings =
        new LocationSettings(
            new LocationSettings.PaymentMethods(true, true, false),
            new LocationSettings.Tips(false, List.of(12, 20)),
            new LocationSettings.SocialLinks("https://example.com", null, null, null),
            false,
            null);

    inOwner(() -> {
      Location location = locations.findById(id).orElseThrow();
      location.changeOrderingRules(rules);
      location.changeSettings(settings);
      location.locateAt(40.7128, -74.006);
      return locations.save(location);
    });

    Location found = inOwner(() -> locations.findById(id).orElseThrow());
    assertThat(found.getOrderingRules()).isEqualTo(rules);
    assertThat(found.getSettings()).isEqualTo(settings);
    assertThat(found.getPoint().orElseThrow().getY()).isEqualTo(40.7128);
    assertThat(found.getPoint().orElseThrow().getX()).isEqualTo(-74.006);
    assertThat(
            jdbc.sql("select ST_SRID(point) from locations where id = :id")
                .param("id", id)
                .query(Integer.class)
                .single())
        .isEqualTo(4326);
  }

  @Test
  void replaceWeeklyHours_storesTheWeekAndRaisesTheVersion() {
    UUID id = saveLocation("main-street");
    long before = inOwner(() -> locations.findById(id).orElseThrow().getVersion());
    List<OpeningWindow> week =
        List.of(
            new OpeningWindow(DayOfWeek.FRIDAY, LocalTime.of(18, 0), LocalTime.of(2, 0)),
            new OpeningWindow(DayOfWeek.MONDAY, LocalTime.of(17, 0), LocalTime.of(22, 0)),
            new OpeningWindow(DayOfWeek.MONDAY, LocalTime.of(11, 0), LocalTime.of(14, 0)));

    replaceHours(id, week);

    Location found = inOwner(() -> locations.findById(id).orElseThrow());
    assertThat(found.getWeeklyHours()).containsExactly(week.get(2), week.get(1), week.get(0));
    assertThat(found.getVersion()).isGreaterThan(before);
  }

  @Test
  void replaceWeeklyHours_withFewerWindows_removesTheOldRows() {
    UUID id = saveLocation("main-street");
    replaceHours(
        id,
        List.of(
            new OpeningWindow(DayOfWeek.MONDAY, LocalTime.of(9, 0), LocalTime.of(17, 0)),
            new OpeningWindow(DayOfWeek.TUESDAY, LocalTime.of(9, 0), LocalTime.of(17, 0))));

    replaceHours(id, List.of());

    assertThat(inOwner(() -> locations.findById(id).orElseThrow().getWeeklyHours())).isEmpty();
    assertThat(hourRows(id)).isZero();
  }

  @Test
  void save_duplicateSlugInTenant_isRejected() {
    saveLocation("main-street");

    assertThatThrownBy(() -> saveLocation("Main-Street"))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("uq_locations_tenant_id_slug");
  }

  @Test
  void save_sameSlugInAnotherTenant_isAnotherLocation() {
    UUID owners = saveLocation("main-street");
    UUID others =
        TwoTenants.as(tenants.other(), () -> inTransaction(() -> newLocation("main-street")));

    assertThat(others).isNotEqualTo(owners);
  }

  @Test
  void findById_fromAnotherTenant_findsNothing() {
    UUID id = saveLocation("main-street");

    Optional<Location> found =
        TwoTenants.as(tenants.other(), () -> inTransaction(() -> locations.findById(id)));
    assertThat(found).isEmpty();
  }

  @Test
  void delete_archivesTheLocationAndHidesItFromQueries() {
    UUID id = saveLocation("main-street");

    inOwner(() -> {
      locations.delete(locations.findById(id).orElseThrow());
      return null;
    });

    assertThat(inOwner(() -> locations.findById(id))).isEmpty();
    assertThat(inOwner(() -> locations.findBySlug("main-street"))).isEmpty();
    assertThat(
            jdbc.sql("select archived_at is not null from locations where id = :id")
                .param("id", id)
                .query(Boolean.class)
                .single())
        .isTrue();
  }

  @Test
  void specialHours_closedAndOpenDates_readBackInDateOrderWithinTheRange() {
    UUID id = saveLocation("main-street");
    LocalDate christmas = LocalDate.of(2026, 12, 25);
    LocalDate eve = LocalDate.of(2026, 12, 24);
    inOwner(() -> {
      specialHours.save(SpecialHours.closed(id, christmas, "Christmas"));
      specialHours.save(SpecialHours.open(id, eve, LocalTime.of(11, 0), LocalTime.of(15, 0), null));
      specialHours.save(SpecialHours.closed(id, LocalDate.of(2027, 1, 1), null));
      return null;
    });

    List<SpecialHours> found =
        inOwner(() ->
            specialHours.findByLocationIdAndDateBetweenOrderByDate(
                id, eve, LocalDate.of(2026, 12, 31)));

    assertThat(found).extracting(SpecialHours::getDate).containsExactly(eve, christmas);
    assertThat(found.get(0).window())
        .contains(new OpeningWindow(DayOfWeek.THURSDAY, LocalTime.of(11, 0), LocalTime.of(15, 0)));
    assertThat(found.get(1).window()).isEmpty();
    assertThat(found.get(1).getNote()).contains("Christmas");
  }

  @Test
  void specialHours_secondRowForOneDate_isRejected() {
    UUID id = saveLocation("main-street");
    LocalDate date = LocalDate.of(2026, 12, 25);
    inOwner(() -> specialHours.save(SpecialHours.closed(id, date, null)));

    assertThatThrownBy(() -> inOwner(() -> specialHours.save(SpecialHours.closed(id, date, null))))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("uq_location_special_hours_location_id_on_date");
  }

  @Test
  void specialHours_delete_removesTheRow() {
    UUID id = saveLocation("main-street");
    LocalDate date = LocalDate.of(2026, 12, 25);
    inOwner(() -> specialHours.save(SpecialHours.closed(id, date, null)));

    inOwner(() -> {
      specialHours
          .findByLocationIdAndDateBetweenOrderByDate(id, date, date)
          .forEach(specialHours::delete);
      return null;
    });

    assertThat(specialHourRows(id)).isZero();
  }

  private UUID saveLocation(String slug) {
    return inOwner(() -> newLocation(slug));
  }

  private UUID newLocation(String slug) {
    return locations
        .save(
            new Location(
                slug,
                "Main Street",
                address(),
                "+12125550123",
                NEW_YORK,
                Currency.getInstance("USD"),
                "MS-"))
        .getId();
  }

  private void replaceHours(UUID id, List<OpeningWindow> week) {
    inOwner(() -> {
      Location location = locations.findById(id).orElseThrow();
      location.replaceWeeklyHours(week);
      return locations.saveAndFlush(location);
    });
  }

  private static PostalAddress address() {
    return new PostalAddress("1 Main St", null, "New York", "NY", "10001", "US");
  }

  private <T> T inOwner(Supplier<T> work) {
    return TwoTenants.as(tenants.owner(), () -> inTransaction(work));
  }

  private <T> T inTransaction(Supplier<T> work) {
    return transaction.execute(status -> work.get());
  }

  private UUID storedTenant(UUID id) {
    return jdbc.sql("select tenant_id from locations where id = :id")
        .param("id", id)
        .query(UUID.class)
        .single();
  }

  private int hourRows(UUID locationId) {
    return jdbc.sql("select count(*) from location_hours where location_id = :id")
        .param("id", locationId)
        .query(Integer.class)
        .single();
  }

  private int specialHourRows(UUID locationId) {
    return jdbc.sql("select count(*) from location_special_hours where location_id = :id")
        .param("id", locationId)
        .query(Integer.class)
        .single();
  }
}
