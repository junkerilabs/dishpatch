package dev.manish.dishpatch.shared.json;

import java.math.BigDecimal;
import tools.jackson.core.JacksonException;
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
 *
 * <p>The number is written in full and has a bounded length. An exponent makes a few characters
 * stand for a number too large to calculate with, so it is refused here, before any rule sees it.
 */
final class StringDecimalDeserializer extends StdScalarDeserializer<BigDecimal> {

  /** Far longer than any amount, rate or coordinate the API takes. */
  static final int MAX_LENGTH = 40;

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
    if (text.length() > MAX_LENGTH) {
      throw notInFull(context, text.substring(0, MAX_LENGTH));
    }
    try {
      BigDecimal value = new BigDecimal(text);
      if (text.indexOf('e') >= 0 || text.indexOf('E') >= 0) {
        throw notInFull(context, text);
      }
      return value;
    } catch (NumberFormatException malformed) {
      throw context.weirdStringException(text, BigDecimal.class, "not a decimal number");
    }
  }

  private static JacksonException notInFull(DeserializationContext context, String text) {
    return context.weirdStringException(
        text,
        BigDecimal.class,
        "a decimal is written in full, with at most %d characters".formatted(MAX_LENGTH));
  }
}
