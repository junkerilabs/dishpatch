package dev.manish.dishpatch.inquiry.application;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * How long a guest's message is kept (KAN-314).
 *
 * @param retention a message older than this is deleted; at least a day, so that a mistyped value
 *     cannot empty the list
 */
@Validated
@ConfigurationProperties("dishpatch.contact-messages")
public record ContactMessageRetentionProperties(
    @NotNull @DurationMin(days = 1) @DefaultValue("90d") Duration retention) {}
