package dev.manish.dishpatch.shared.logging;

import org.springframework.boot.json.JsonWriter;
import org.springframework.boot.logging.structured.StructuredLoggingJsonMembersCustomizer;

/**
 * Applies {@link SensitiveDataMasker} to every string value of every structured log line: the
 * message, MDC fields, key-value pairs and stack traces.
 *
 * <p>Spring Boot creates it from {@code logging.structured.json.customizer}, before the application
 * context exists, so it has no dependencies.
 */
public class MaskingJsonMembersCustomizer
    implements StructuredLoggingJsonMembersCustomizer<Object> {

  @Override
  public void customize(JsonWriter.Members<Object> members) {
    members.applyingValueProcessor(
        JsonWriter.ValueProcessor.of(String.class, SensitiveDataMasker::mask));
  }
}
