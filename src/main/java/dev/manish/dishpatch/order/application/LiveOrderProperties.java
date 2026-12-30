package dev.manish.dishpatch.order.application;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Settings of the live order streams (KAN-107).
 *
 * @param heartbeat how long a stream stays silent before a heartbeat goes out; below the idle
 *     timeout of every proxy in front, which closes a silent connection
 * @param maxDuration the longest one stream lasts; the client then connects again, which checks its
 *     access afresh
 * @param catchUpWindow how far back a client that connects again is told what it missed
 * @param maxStreams the most streams one instance holds
 * @param maxStreamsPerUser the most streams one person holds on one instance
 * @param maxStreamsPerDevice the most streams one paired screen holds on one instance (KAN-383)
 */
@Validated
@ConfigurationProperties("dishpatch.live-orders")
public record LiveOrderProperties(
    @NotNull @DurationMin(millis = 50) Duration heartbeat,
    @NotNull @DurationMin(seconds = 1) Duration maxDuration,
    @NotNull @DurationMin(seconds = 1) Duration catchUpWindow,
    @Min(1) int maxStreams,
    @Min(1) int maxStreamsPerUser,
    @Min(1) int maxStreamsPerDevice) {}
