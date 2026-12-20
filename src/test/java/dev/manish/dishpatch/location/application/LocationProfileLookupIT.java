package dev.manish.dishpatch.location.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.Address;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.ZoneId;
import java.util.Currency;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;

/** The location details other modules read, against Postgres (KAN-141). */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class LocationProfileLookupIT {

  @Autowired private LocationProfiles profiles;
  @Autowired private LocationRepository locations;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TransactionTemplate transaction;

  @Test
  void find_givesTheBoundTenantsLocationOnly() {
    TwoTenants tenants =
        TwoTenants.create(tenantRepository, "prof-" + UUID.randomUUID().toString().substring(0, 8));
    UUID id =
        TwoTenants.as(
            tenants.owner(),
            () ->
                transaction.execute(status ->
                    locations
                        .save(
                            new Location(
                                "main",
                                "Main Street",
                                new PostalAddress(
                                    "1 Main St", "Suite 2", "Austin", "TX", "78701", "US"),
                                "+15125550123",
                                ZoneId.of("America/Chicago"),
                                Currency.getInstance("USD"),
                                "M-"))
                        .getId()));

    LocationProfiles.LocationProfile profile =
        TwoTenants.as(tenants.owner(), () -> profiles.find(id)).orElseThrow();

    assertThat(profile.name()).isEqualTo("Main Street");
    assertThat(profile.address())
        .isEqualTo(new Address("1 Main St", "Suite 2", "Austin", "TX", "78701", "US"));
    assertThat(profile.phone()).isEqualTo("+15125550123");
    assertThat(profile.timeZone()).isEqualTo(ZoneId.of("America/Chicago"));
    assertThat(profile.currency()).isEqualTo(Currency.getInstance("USD"));
    assertThat(TwoTenants.as(tenants.other(), () -> profiles.find(id))).isEmpty();
    assertThat(TwoTenants.as(tenants.owner(), () -> profiles.find(UUID.randomUUID()))).isEmpty();
  }

  @Test
  void find_archivedLocation_isEmpty() {
    TwoTenants tenants =
        TwoTenants.create(tenantRepository, "arch-" + UUID.randomUUID().toString().substring(0, 8));
    UUID id =
        TwoTenants.as(
            tenants.owner(),
            () ->
                transaction.execute(status ->
                    locations
                        .save(
                            new Location(
                                "side",
                                "Side Street",
                                new PostalAddress("2 Side St", null, "Austin", "TX", "78702", "US"),
                                "+15125550124",
                                ZoneId.of("America/Chicago"),
                                Currency.getInstance("USD"),
                                "S-"))
                        .getId()));

    assertThat(TwoTenants.as(tenants.owner(), () -> profiles.find(id)))
        .get()
        .extracting(profile -> profile.address().line2())
        .isEqualTo("");

    TwoTenants.as(
        tenants.owner(),
        () -> {
          transaction.executeWithoutResult(
              status -> locations.delete(locations.findById(id).orElseThrow()));
          return null;
        });

    assertThat(TwoTenants.as(tenants.owner(), () -> profiles.find(id))).isEmpty();
  }

  @Test
  void find_withoutId_isRefused() {
    assertThatNullPointerException().isThrownBy(() -> profiles.find(null));
  }
}
