package dev.manish.dishpatch.support;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Registers a restaurant's storefront host names in integration tests (KAN-158, KAN-297). */
public final class StorefrontDomains {

  private static final String INSERT =
      """
      insert into tenant_domains (id, tenant_id, domain, verification_token, verified_at)
      values (?, ?, ?, ?, ?)
      """;

  private StorefrontDomains() {}

  /**
   * Registers a host name for a restaurant.
   *
   * @param jdbc a client on the test database
   * @param tenantId the restaurant
   * @param domain the host name, in lower case
   * @param verifiedAt when its ownership was proved, or {@code null} for an unverified host
   */
  public static void add(
      JdbcClient jdbc, UUID tenantId, String domain, @Nullable Instant verifiedAt) {
    jdbc.sql(INSERT)
        .params(
            UUID.randomUUID(),
            tenantId,
            domain,
            TestData.hex(32),
            verifiedAt == null ? null : OffsetDateTime.ofInstant(verifiedAt, ZoneOffset.UTC))
        .update();
  }
}
