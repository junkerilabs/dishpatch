package dev.manish.dishpatch.inquiry.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.inquiry.Handover;
import dev.manish.dishpatch.support.TestData;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class SendCateringInquiryRequestTest {

  private static final Validator VALIDATOR =
      Validation.buildDefaultValidatorFactory().getValidator();
  private static final LocalDateTime NOON = LocalDateTime.parse("2027-06-12T12:00:00");
  private static final String EMAIL = TestData.email();

  @Test
  void validate_everyPartIsNeeded() {
    assertThat(refused(new SendCateringInquiryRequest(null, null, null, null, null, null, null)))
        .containsExactlyInAnyOrder(
            "name", "email", "phone", "time", "guests", "handover", "message");
  }

  @Test
  void validate_refusesWhatIsNotContactOrTooLong() {
    assertThat(
            refused(
                new SendCateringInquiryRequest(
                    "Ana\nBcc: x", "nobody", "555", NOON, 0, Handover.PICKUP, "x".repeat(2001))))
        .containsExactlyInAnyOrder("name", "email", "phone", "guests", "message");
    assertThat(
            refused(
                new SendCateringInquiryRequest(
                    "Ana", EMAIL, "+12175550123", NOON, 80, Handover.PICKUP, "Lunch\nfor all")))
        .isEmpty();
  }

  @Test
  void contactDetails_stayOutOfLogs() {
    SendCateringInquiryRequest request =
        new SendCateringInquiryRequest(
            "Ana", EMAIL, "+12175550123", NOON, 80, Handover.PICKUP, "Our wedding");

    assertThat(request.toString()).doesNotContain(EMAIL).doesNotContain("wedding");
    assertThat(request.contact().toString()).doesNotContain(EMAIL);
  }

  private static List<String> refused(SendCateringInquiryRequest request) {
    return VALIDATOR.validate(request).stream()
        .map(violation -> violation.getPropertyPath().toString())
        .distinct()
        .toList();
  }
}
