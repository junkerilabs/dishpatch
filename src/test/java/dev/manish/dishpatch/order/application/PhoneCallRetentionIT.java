package dev.manish.dishpatch.order.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Runs the nightly delete against PostgreSQL: every restaurant's old calls go. */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class PhoneCallRetentionIT {

  private static final PhoneCallRetentionProperties NINETY_DAYS =
      new PhoneCallRetentionProperties(Duration.ofDays(90));

  @Autowired private TenantRepository tenantRepository;
  @Autowired private TenantJdbc tenantJdbc;
  @Autowired private DataSource dataSource;

  @Test
  void deletesOnlyOldCalls_forEveryRestaurant() {
    Instant now = Instant.now();
    TwoTenants tenants =
        TwoTenants.create(tenantRepository, "calls-%s".formatted(UUID.randomUUID()));
    final UUID old = called(tenants.owner(), now.minus(Duration.ofDays(91)));
    final UUID othersOld = called(tenants.other(), now.minus(Duration.ofDays(200)));
    final UUID recent = called(tenants.owner(), now.minus(Duration.ofDays(89)));

    int deleted =
        PhoneCallRetention.deleteOld(tenantJdbc, NINETY_DAYS, Clock.fixed(now, ZoneOffset.UTC));

    // The database is shared with other tests, so count at least this test's two old calls.
    assertThat(deleted).isGreaterThanOrEqualTo(2);
    assertThat(exists(old)).isFalse();
    assertThat(exists(othersOld)).isFalse();
    assertThat(exists(recent)).isTrue();
  }

  private UUID called(Tenant tenant, Instant at) {
    JdbcClient jdbc = JdbcClient.create(dataSource);
    UUID location = TestLocations.insert(jdbc, tenant.getId());
    UUID id = UUID.randomUUID();
    jdbc.sql("insert into phone_calls (id, tenant_id, location_id, started_at) values (?, ?, ?, ?)")
        .params(id, tenant.getId(), location, OffsetDateTime.ofInstant(at, ZoneOffset.UTC))
        .update();
    return id;
  }

  private boolean exists(UUID id) {
    return JdbcClient.create(dataSource)
        .sql("select count(*) from phone_calls where id = ?")
        .param(id)
        .query(Integer.class)
        .single()
        .equals(1);
  }
}
