package dev.manish.dishpatch.shared.validation;

import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.BeanProperty;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.deser.jdk.StringDeserializer;
import tools.jackson.databind.deser.std.StdScalarDeserializer;
import tools.jackson.databind.type.LogicalType;

/**
 * Reads JSON strings with leading and trailing whitespace removed, so {@code " Pad Thai "} is
 * stored as {@code "Pad Thai"} and a value of only spaces fails {@code @NotBlank}. Nothing else
 * about the text changes. Properties marked {@link KeepWhitespace} are read as sent.
 */
final class TrimmingStringDeserializer extends StdScalarDeserializer<String> {

  /** The shared instance; the deserializer holds no state. */
  static final TrimmingStringDeserializer INSTANCE = new TrimmingStringDeserializer();

  /** Creates the deserializer. */
  private TrimmingStringDeserializer() {
    super(String.class);
  }

  /**
   * Reads a string and strips its surrounding whitespace.
   *
   * @param parser the parser positioned on the value
   * @param context the deserialization context
   * @return the stripped string, or {@code null} for a JSON null
   * @throws JacksonException if the value cannot be read as a string
   */
  @Override
  public String deserialize(JsonParser parser, DeserializationContext context) {
    String value = StringDeserializer.instance.deserialize(parser, context);
    return value == null ? null : value.strip();
  }

  /**
   * Leaves strings untouched for properties marked {@link KeepWhitespace}.
   *
   * @param context the deserialization context
   * @param property the property being read, or {@code null} for a root value
   * @return the deserializer to use for that property
   */
  @Override
  public ValueDeserializer<?> createContextual(
      DeserializationContext context, BeanProperty property) {
    if (property != null && property.getAnnotation(KeepWhitespace.class) != null) {
      return StringDeserializer.instance;
    }
    return this;
  }

  /**
   * Strings are text.
   *
   * @return {@link LogicalType#Textual}
   */
  @Override
  public LogicalType logicalType() {
    return LogicalType.Textual;
  }
}
