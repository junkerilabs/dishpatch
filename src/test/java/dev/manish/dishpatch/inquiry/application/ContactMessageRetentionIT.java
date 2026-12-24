package dev.manish.dishpatch.inquiry.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.inquiry.ContactMessageView.Sender;
import dev.manish.dishpatch.inquiry.ContactSubject;
import dev.manish.dishpatch.inquiry.domain.ContactMessage;
import dev.manish.dishpatch.inquiry.infrastructure.ContactMessageRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Runs the nightly delete against PostgreSQL (KAN-314): every restaurant's old messages go. */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class ContactMessageRetentionIT {

  private static final ContactMessageRetentionProperties NINETY_DAYS =
      new ContactMessageRetentionProperties(Duration.ofDays(90));

  @Autowired private ContactMessageRepository messages;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TenantJdbc tenantJdbc;
  @Autowired private DataSource dataSource;

  @Test
  void deletesOnlyOldMessages_forEveryRestaurant() {
    Instant now = Instant.now();
    TwoTenants tenants =
        TwoTenants.create(tenantRepository, "contact-%s".formatted(UUID.randomUUID()));
    final UUID old = received(tenants.owner(), now.minus(Duration.ofDays(91)));
    final UUID othersOld = received(tenants.other(), now.minus(Duration.ofDays(200)));
    final UUID recent = received(tenants.owner(), now.minus(Duration.ofDays(89)));

    int deleted =
        ContactMessageRetention.deleteOld(
            tenantJdbc, NINETY_DAYS, Clock.fixed(now, ZoneOffset.UTC));

    // The database is shared with other tests, so count at least this test's two old messages.
    assertThat(deleted).isGreaterThanOrEqualTo(2);
    assertThat(exists(old)).isFalse();
    assertThat(exists(othersOld)).isFalse();
    assertThat(exists(recent)).isTrue();
  }

  private UUID received(Tenant tenant, Instant at) {
    UUID location = TestLocations.insert(JdbcClient.create(dataSource), tenant.getId());
    return TwoTenants.as(
        tenant,
        () ->
            messages
                .save(
                    new ContactMessage(
                        location,
                        ContactSubject.FEEDBACK,
                        "Great momo.",
                        new Sender("Ana", TestData.email(), null),
                        at))
                .getId());
  }

  private boolean exists(UUID id) {
    return JdbcClient.create(dataSource)
        .sql("select count(*) from contact_messages where id = ?")
        .param(id)
        .query(Integer.class)
        .single()
        .equals(1);
  }
}
