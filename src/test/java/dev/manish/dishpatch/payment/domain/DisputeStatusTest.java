package dev.manish.dishpatch.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class DisputeStatusTest {

  @ParameterizedTest
  @CsvSource({
    "warning_needs_response, WARNING_NEEDS_RESPONSE",
    "warning_under_review, WARNING_UNDER_REVIEW",
    "warning_closed, WARNING_CLOSED",
    "needs_response, NEEDS_RESPONSE",
    "under_review, UNDER_REVIEW",
    "won, WON",
    "lost, LOST",
    "prevented, PREVENTED"
  })
  void readsEveryStatusStripeDocuments(String stripe, DisputeStatus status) {
    assertThat(DisputeStatus.fromStripe(stripe)).isEqualTo(status);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {" ", "charge_refunded"})
  void refusesWhatStripeDoesNotDocument(String stripe) {
    assertThatThrownBy(() -> DisputeStatus.fromStripe(stripe))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void onlyClosingStatuses_haveAnOutcome() {
    assertThat(DisputeStatus.NEEDS_RESPONSE.outcome()).isEmpty();
    assertThat(DisputeStatus.WARNING_UNDER_REVIEW.outcome()).isEmpty();
    assertThat(DisputeStatus.LOST.outcome()).contains(DisputeOutcome.LOST);
    assertThat(DisputeStatus.WARNING_CLOSED.outcome()).contains(DisputeOutcome.CLOSED);
  }

  @Test
  void onlyWarnings_areInquiries() {
    assertThat(DisputeStatus.values())
        .filteredOn(DisputeStatus::inquiry)
        .containsExactly(
            DisputeStatus.WARNING_NEEDS_RESPONSE,
            DisputeStatus.WARNING_UNDER_REVIEW,
            DisputeStatus.WARNING_CLOSED);
  }
}
