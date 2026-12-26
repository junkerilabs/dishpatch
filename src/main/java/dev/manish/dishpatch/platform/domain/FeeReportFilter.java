package dev.manish.dishpatch.platform.domain;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

/**
 * Which orders a fee report covers (KAN-235, KAN-236). The days are each location's own.
 *
 * @param from the first day
 * @param to the last day
 * @param tenantId only this restaurant, or empty for all
 * @param locationId only this location, or empty for all
 */
public record FeeReportFilter(
    LocalDate from, LocalDate to, Optional<UUID> tenantId, Optional<UUID> locationId) {}
