package dev.manish.dishpatch.shared.persistence;

import jakarta.validation.constraints.NotNull;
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
 */
@Validated
@ConfigurationProperties("dishpatch.database")
public record DatabaseProperties(
    @NotNull @DurationMin(millis = 1) @DefaultValue("500ms") Duration slowQueryThreshold) {}
