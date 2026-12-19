package dev.manish.dishpatch.shared.json;

import java.math.BigDecimal;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.deser.std.StdScalarDeserializer;

/**
 * Reads a {@link BigDecimal} only from a JSON string, such as {@code "12.50"}.
 *
 * <p>Decimals are written as strings, and a JSON number would pass through a binary floating point
 * value in many clients before it reaches us. Refusing numbers on the way in keeps amounts exact
 * and makes a client that sends {@code 12.5} fail loudly instead of working by luck.
 */
final class StringDecimalDeserializer extends StdScalarDeserializer<BigDecimal> {

  /** Creates the deserializer for {@link BigDecimal} values. */
  StringDecimalDeserializer() {
    super(BigDecimal.class);
  }

  @Override
  public BigDecimal deserialize(JsonParser parser, DeserializationContext context) {
    if (!parser.hasToken(JsonToken.VALUE_STRING)) {
      throw context.wrongTokenException(
          parser, BigDecimal.class, JsonToken.VALUE_STRING, "a decimal is written as a string");
    }
    String text = parser.getString().trim();
    try {
      return new BigDecimal(text);
    } catch (NumberFormatException malformed) {
      throw context.weirdStringException(text, BigDecimal.class, "not a decimal number");
    }
  }
}
