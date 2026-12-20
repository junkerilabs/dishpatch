package dev.manish.dishpatch.shared.validation;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import jakarta.validation.constraints.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Free text is kept as typed, markup included, but control characters are refused (BR-012). */
class PlainTextTest {

  private static final ValidatorFactory FACTORY = Validation.buildDefaultValidatorFactory();
  private static final Validator VALIDATOR = FACTORY.getValidator();

  record Text(
      @Pattern(regexp = PlainText.ONE_LINE) String name,
      @Pattern(regexp = PlainText.LINES) String note) {}

  @AfterAll
  static void close() {
    FACTORY.close();
  }

  @Test
  void markupAccentsAndEmoji_areKeptAsTyped() {
    assertThat(VALIDATOR.validate(new Text("José <b>& co</b> 🍕", "<no onions>"))).isEmpty();
  }

  @Test
  void notes_mayRunOverSeveralLines_butNamesMayNot() {
    assertThat(VALIDATOR.validate(new Text("Ana", "No onions\r\n\tRing twice"))).isEmpty();
    assertThat(VALIDATOR.validate(new Text("Ana\nSmith", "ok"))).hasSize(1);
  }

  @ParameterizedTest
  @ValueSource(strings = {"\u0000", "\u0007", "\u001b[2J", "\u007f", "\u0085"})
  void controlCharacters_areRefusedEverywhere(String control) {
    assertThat(VALIDATOR.validate(new Text("Ana" + control, "note" + control))).hasSize(2);
  }
}
