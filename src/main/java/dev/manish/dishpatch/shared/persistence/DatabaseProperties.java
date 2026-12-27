package dev.manish.dishpatch.shared.persistence;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Database settings owned by the application rather than by Spring Boot or the connection pool.
 *
 * <p>Pool size, connection wait and the per-connection statement and lock timeouts are set under
 * {@code spring.datasource.hikari} in {@code application.yml}.
 *
 * @param slowQueryThreshold statements that run at least this long are logged with their duration
 * @param replica the read replica that reports may use (KAN-184)
 */
@Validated
@ConfigurationProperties("dishpatch.database")
public record DatabaseProperties(
    @NotNull @DurationMin(millis = 1) @DefaultValue("500ms") Duration slowQueryThreshold,
    @NotNull @Valid @DefaultValue Replica replica) {

  /**
   * A standby of the database that reports and exports read, so they don't compete with checkout.
   *
   * @param url its JDBC URL ({@code DATABASE_REPLICA_URL}), or empty to use the one database
   * @param poolMaxSize the most connections reports hold to it at once
   * @param maxLag how far behind the primary it may be before reports read the primary instead
   * @param checkInterval how often its lag is measured
   */
  public record Replica(
      String url,
      @Positive @DefaultValue("5") int poolMaxSize,
      @NotNull @DurationMin(millis = 1) @DefaultValue("30s") Duration maxLag,
      @NotNull @DurationMin(millis = 1) @DefaultValue("10s") Duration checkInterval) {}
}
