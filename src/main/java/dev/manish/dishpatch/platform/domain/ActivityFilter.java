package dev.manish.dishpatch.platform.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * Which events of the activity log to read (KAN-163). Every part is optional.
 *
 * @param tenantId only events in or about this restaurant, or {@code null}
 * @param actorId only events by this user or operator, or {@code null}
 * @param actorKind only events by this kind of actor, or {@code null}
 * @param action only this action, or {@code null}
 * @param from only events at or after this time, or {@code null}
 * @param to only events before this time, or {@code null}
 * @param text text in the restaurant's name or the detail, or {@code null}
 */
public record ActivityFilter(
    UUID tenantId,
    UUID actorId,
    ActivityEntry.ActorKind actorKind,
    String action,
    Instant from,
    Instant to,
    String text) {}
