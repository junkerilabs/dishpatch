package dev.manish.dishpatch.review.domain;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** A customer's review of a location, entered by a manager. */
@Entity
@Table(name = "reviews")
public class Review extends TenantOwnedEntity {

  /** The longest reviewer name. */
  public static final int MAX_REVIEWER_NAME_LENGTH = 100;

  /** The longest review text. */
  public static final int MAX_BODY_LENGTH = 5000;

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false, updatable = false)
  private String reviewerName;

  @Column(nullable = false, updatable = false)
  private short rating;

  @Column(nullable = false, updatable = false)
  private String body;

  @Column(nullable = false, updatable = false)
  private Instant reviewedAt;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private ReviewSource source;

  private boolean hidden;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected Review() {}

  /**
   * A visible review. The details are checked here rather than by request validation, so a caller
   * who may not add reviews is refused before its input is read.
   *
   * @param locationId the location reviewed
   * @param reviewerName who wrote it; surrounding spaces are dropped
   * @param rating stars from 1 to 5
   * @param body what they wrote; surrounding spaces are dropped
   * @param reviewedAt when they wrote it
   * @param source where they posted it
   * @throws DomainException {@code VALIDATION_FAILED} when a detail is missing or out of range
   */
  public Review(
      UUID locationId,
      String reviewerName,
      Integer rating,
      String body,
      Instant reviewedAt,
      ReviewSource source) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.reviewerName = text(reviewerName, "reviewerName", MAX_REVIEWER_NAME_LENGTH);
    if (rating == null || rating < 1 || rating > 5) {
      throw invalid("rating must be from 1 to 5.");
    }
    this.rating = rating.shortValue();
    this.body = text(body, "body", MAX_BODY_LENGTH);
    if (reviewedAt == null) {
      throw invalid("reviewedAt is required.");
    }
    this.reviewedAt = reviewedAt;
    if (source == null) {
      throw invalid("source is required.");
    }
    this.source = source;
  }

  /** A required text, stripped, of at most {@code max} characters. */
  private static String text(String value, String field, int max) {
    String stripped = value == null ? "" : value.strip();
    if (stripped.isEmpty() || stripped.length() > max) {
      throw invalid("%s must be 1 to %d characters.".formatted(field, max));
    }
    return stripped;
  }

  /** The validation failure for one detail. */
  private static DomainException invalid(String detail) {
    return new DomainException(PlatformErrorCode.VALIDATION_FAILED, detail);
  }

  /**
   * Hides the review from the public list, or shows it again.
   *
   * @param hidden whether to hide it
   */
  public void setHidden(boolean hidden) {
    this.hidden = hidden;
  }

  /**
   * The location reviewed.
   *
   * @return the location id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * Who wrote the review.
   *
   * @return the reviewer's name
   */
  public String getReviewerName() {
    return reviewerName;
  }

  /**
   * The stars given.
   *
   * @return 1 to 5
   */
  public int getRating() {
    return rating;
  }

  /**
   * What the reviewer wrote.
   *
   * @return the text
   */
  public String getBody() {
    return body;
  }

  /**
   * When the reviewer wrote it.
   *
   * @return the time
   */
  public Instant getReviewedAt() {
    return reviewedAt;
  }

  /**
   * Where the reviewer posted it.
   *
   * @return the source
   */
  public ReviewSource getSource() {
    return source;
  }

  /**
   * Whether the review is left out of the public list.
   *
   * @return whether it is hidden
   */
  public boolean isHidden() {
    return hidden;
  }

  /**
   * The version If-Match compares.
   *
   * @return the row version
   */
  public long getVersion() {
    return version;
  }
}
