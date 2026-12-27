package dev.manish.dishpatch.platform.domain;

import java.util.UUID;

/**
 * The location a report's row is about.
 *
 * @param tenantId the restaurant
 * @param tenantName its name
 * @param locationId the location
 * @param locationName its name
 */
public record ReportedLocation(
    UUID tenantId, String tenantName, UUID locationId, String locationName) {}
