package dev.manish.dishpatch.platform.application;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * How the job that looks up storefront domains' verification records again runs.
 *
 * @param interval how long the job waits between runs
 * @param grace how long a record that used to be there may be gone before its domain is no longer
 *     verified
 * @param enabled whether the job runs on its schedule
 */
@Validated
@ConfigurationProperties("dishpatch.domain-checks")
public record DomainCheckProperties(
    @NotNull @DurationMin(minutes = 5) @DefaultValue("PT6H") Duration interval,
    @NotNull @DurationMin(hours = 1) @DefaultValue("P7D") Duration grace,
    @DefaultValue("true") boolean enabled) {}
