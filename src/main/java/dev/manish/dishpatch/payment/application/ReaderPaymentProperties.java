package dev.manish.dishpatch.payment.application;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * How payments on card readers that nobody finished are ended (KAN-374).
 *
 * @param endAfter how long a guest has to hold their card to the reader
 * @param batchSize the most payments one run ends per restaurant
 * @param interval how long the job waits between runs
 * @param enabled whether the job runs on its schedule
 */
@Validated
@ConfigurationProperties("dishpatch.reader-payments")
public record ReaderPaymentProperties(
    @NotNull @DefaultValue("PT15M") Duration endAfter,
    @Positive @Max(1000) @DefaultValue("50") int batchSize,
    @NotNull @DefaultValue("PT5M") Duration interval,
    @DefaultValue("true") boolean enabled) {}
