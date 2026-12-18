package dev.manish.dishpatch.shared.validation;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class SharedConstraintsTest {

  private static final Instant NINE_AM = Instant.parse("2026-12-18T09:00:00Z");

  private static ValidatorFactory factory;
  private static Validator validator;

  @BeforeAll
  static void createValidator() {
    factory = Validation.buildDefaultValidatorFactory();
    validator = factory.getValidator();
  }

  @AfterAll
  static void closeValidator() {
    factory.close();
  }

  record SlugHolder(@Slug String value) {}

  record PhoneHolder(@PhoneNumber String value) {}

  record PriceHolder(@MoneyAmount BigDecimal value) {}

  record AdjustmentHolder(@MoneyAmount(allowNegative = true) BigDecimal value) {}

  @TimeRange(field = "closesAt")
  record Window(Instant opensAt, Instant closesAt) implements RangeBounds<Instant> {

    @Override
    public Instant rangeStart() {
      return opensAt;
    }

    @Override
    public Instant rangeEnd() {
      return closesAt;
    }
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"a", "pad-thai", "combo-2", "x1-y2-z3"})
  void slug_wellFormed_isValid(String value) {
    assertThat(validator.validate(new SlugHolder(value))).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"", "Pad-Thai", "pad_thai", "pad--thai", "-pad", "pad-", "pad thai", "café"})
  void slug_malformed_isRejected(String value) {
    assertThat(codes(validator.validate(new SlugHolder(value)))).containsExactly("Slug");
  }

  @Test
  void slug_overMaximumLength_isRejected() {
    assertThat(validator.validate(new SlugHolder("a".repeat(SlugValidator.MAX_LENGTH)))).isEmpty();
    assertThat(validator.validate(new SlugHolder("a".repeat(SlugValidator.MAX_LENGTH + 1))))
        .hasSize(1);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"+15551234567", "+447911123456", "+9771234567", "+123456789012345"})
  void phone_internationalFormat_isValid(String value) {
    assertThat(validator.validate(new PhoneHolder(value))).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "15551234567",
        "+05551234567",
        "+1 555 123 4567",
        "+1-555-1234",
        "+123456",
        "+1234567890123456"
      })
  void phone_otherFormat_isRejected(String value) {
    assertThat(codes(validator.validate(new PhoneHolder(value)))).containsExactly("PhoneNumber");
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"0", "12.5", "12.50", "12.500", "9999999999.99", "1E+2"})
  void money_withinLimits_isValid(BigDecimal value) {
    assertThat(validator.validate(new PriceHolder(value))).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"-0.01", "12.505", "10000000000", "0.001"})
  void money_outsideLimits_isRejected(BigDecimal value) {
    assertThat(codes(validator.validate(new PriceHolder(value)))).containsExactly("MoneyAmount");
  }

  @Test
  void money_negativeAllowed_acceptsNegativeAndExplainsOtherFailures() {
    assertThat(validator.validate(new AdjustmentHolder(new BigDecimal("-3.25")))).isEmpty();

    Set<ConstraintViolation<AdjustmentHolder>> violations =
        validator.validate(new AdjustmentHolder(new BigDecimal("-3.255")));

    assertThat(violations)
        .singleElement()
        .extracting(ConstraintViolation::getMessage)
        .isEqualTo(MoneyAmountValidator.SIGNED_MESSAGE);
  }

  @Test
  void timeRange_endAfterStartOrMissing_isValid() {
    assertThat(validator.validate(new Window(NINE_AM, NINE_AM.plusSeconds(60)))).isEmpty();
    assertThat(validator.validate(new Window(NINE_AM, null))).isEmpty();
    assertThat(validator.validate(new Window(null, NINE_AM))).isEmpty();
  }

  @Test
  void timeRange_endNotAfterStart_isReportedOnTheEndField() {
    Set<ConstraintViolation<Window>> sameInstant = validator.validate(new Window(NINE_AM, NINE_AM));
    Set<ConstraintViolation<Window>> reversed =
        validator.validate(new Window(NINE_AM, NINE_AM.minusSeconds(60)));

    assertThat(sameInstant)
        .singleElement()
        .satisfies(violation -> {
          assertThat(violation.getPropertyPath()).hasToString("closesAt");
          assertThat(violation.getMessage()).isEqualTo("must be after the start");
        });
    assertThat(reversed).hasSize(1);
  }

  private static <T> Set<String> codes(Set<ConstraintViolation<T>> violations) {
    return violations.stream()
        .map(v -> v.getConstraintDescriptor().getAnnotation().annotationType().getSimpleName())
        .collect(Collectors.toSet());
  }
}
