package dev.manish.dishpatch.identity.application;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Settings of tills and kitchen screens under {@code dishpatch.identity.devices}.
 *
 * @param limitPerLocation how many a location may have paired at once until an operator gives it a
 *     limit of its own
 */
@Validated
@ConfigurationProperties("dishpatch.identity.devices")
public record DeviceProperties(
    @Min(0) @Max(DeviceLimits.HIGHEST) @DefaultValue("5") int limitPerLocation) {}
