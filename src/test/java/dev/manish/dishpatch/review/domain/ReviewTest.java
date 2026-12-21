package dev.manish.dishpatch.review.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.time.Instant;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class ReviewTest {

  private static final Instant WRITTEN = Instant.parse("2026-11-02T18:30:00Z");

  @Test
  void constructor_keepsTheDetails_strippedAndVisible() {
    UUID location = UUID.randomUUID();
    Review review =
        new Review(location, " Priya S. ", 4, " Great momo. ", WRITTEN, ReviewSource.YELP);

    assertThat(review.getLocationId()).isEqualTo(location);
    assertThat(review.getReviewerName()).isEqualTo("Priya S.");
    assertThat(review.getRating()).isEqualTo(4);
    assertThat(review.getBody()).isEqualTo("Great momo.");
    assertThat(review.getReviewedAt()).isEqualTo(WRITTEN);
    assertThat(review.getSource()).isEqualTo(ReviewSource.YELP);
    assertThat(review.isHidden()).isFalse();
    assertThat(review.getVersion()).isZero();
  }

  @Test
  void setHidden_hidesAndShows() {
    Review review = new Review(UUID.randomUUID(), "Ana", 5, "Lovely.", WRITTEN, ReviewSource.OTHER);

    review.setHidden(true);
    assertThat(review.isHidden()).isTrue();
    review.setHidden(false);
    assertThat(review.isHidden()).isFalse();
  }

  @Test
  void constructor_noLocation_isProgrammingError() {
    assertThatNullPointerException()
        .isThrownBy(() -> new Review(null, "Ana", 5, "Lovely.", WRITTEN, ReviewSource.GOOGLE));
  }

  static Stream<Arguments> invalidDetails() {
    String longName = "n".repeat(Review.MAX_REVIEWER_NAME_LENGTH + 1);
    String longBody = "b".repeat(Review.MAX_BODY_LENGTH + 1);
    return Stream.of(
        Arguments.of(null, 5, "Lovely.", WRITTEN, ReviewSource.GOOGLE, "reviewerName"),
        Arguments.of("  ", 5, "Lovely.", WRITTEN, ReviewSource.GOOGLE, "reviewerName"),
        Arguments.of(longName, 5, "Lovely.", WRITTEN, ReviewSource.GOOGLE, "reviewerName"),
        Arguments.of("Ana", null, "Lovely.", WRITTEN, ReviewSource.GOOGLE, "rating"),
        Arguments.of("Ana", 0, "Lovely.", WRITTEN, ReviewSource.GOOGLE, "rating"),
        Arguments.of("Ana", 6, "Lovely.", WRITTEN, ReviewSource.GOOGLE, "rating"),
        Arguments.of("Ana", 5, null, WRITTEN, ReviewSource.GOOGLE, "body"),
        Arguments.of("Ana", 5, longBody, WRITTEN, ReviewSource.GOOGLE, "body"),
        Arguments.of("Ana", 5, "Lovely.", null, ReviewSource.GOOGLE, "reviewedAt"),
        Arguments.of("Ana", 5, "Lovely.", WRITTEN, null, "source"));
  }

  @ParameterizedTest
  @MethodSource("invalidDetails")
  void constructor_invalidDetail_isValidationFailure(
      String name, Integer rating, String body, Instant at, ReviewSource source, String field) {
    assertThatThrownBy(() -> new Review(UUID.randomUUID(), name, rating, body, at, source))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> {
              assertThat(e.code()).isEqualTo(PlatformErrorCode.VALIDATION_FAILED);
              assertThat(e.getBody().getDetail()).startsWith(field);
            });
  }
}
