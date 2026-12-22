package dev.manish.dishpatch.location.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * A location that was archived and can be restored (KAN-159).
 *
 * @param id the location id
 * @param slug its short name, still taken
 * @param name its name
 * @param archivedAt when it was archived
 */
public record ArchivedLocation(UUID id, String slug, String name, Instant archivedAt) {}
