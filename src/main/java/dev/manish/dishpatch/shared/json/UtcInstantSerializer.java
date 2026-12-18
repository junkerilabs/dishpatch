package dev.manish.dishpatch.shared.json;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ser.std.StdSerializer;

/**
 * Writes an {@link Instant} as ISO 8601 in UTC with exactly three fractional digits, such as {@code
 * 2026-12-18T14:05:00.000Z}.
 *
 * <p>Jackson's default drops a zero fraction and writes up to nine digits otherwise, so the same
 * kind of value would print in several lengths. Clients get one fixed shape instead.
 */
final class UtcInstantSerializer extends StdSerializer<Instant> {

  private static final DateTimeFormatter FORMAT =
      DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

  /** Creates the serializer for {@link Instant} values. */
  UtcInstantSerializer() {
    super(Instant.class);
  }

  @Override
  public void serialize(Instant value, JsonGenerator generator, SerializationContext context) {
    generator.writeString(FORMAT.format(value));
  }
}
