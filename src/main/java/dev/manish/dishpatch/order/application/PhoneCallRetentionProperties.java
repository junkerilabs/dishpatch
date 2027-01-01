package dev.manish.dishpatch.order.application;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * How long a call is kept.
 *
 * @param retention a call older than this is deleted; at least the week in which staff are reminded
 *     to call back
 */
@Validated
@ConfigurationProperties("dishpatch.phone-calls")
public record PhoneCallRetentionProperties(
    @NotNull @DurationMin(days = 7) @DefaultValue("90d") Duration retention) {}
