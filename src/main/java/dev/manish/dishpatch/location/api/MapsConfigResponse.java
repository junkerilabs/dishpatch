package dev.manish.dishpatch.location.api;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * What the staff map needs to load.
 *
 * @param browserKey the Google Maps key for the browser, restricted by referrer, or null when none
 *     is configured
 */
public record MapsConfigResponse(
    @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED) String browserKey) {}
