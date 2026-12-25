package dev.manish.dishpatch.review.application;

import dev.manish.dishpatch.location.Locations;
import dev.manish.dishpatch.review.domain.Review;
import dev.manish.dishpatch.review.domain.ReviewSource;
import dev.manish.dishpatch.review.infrastructure.ReviewRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The current tenant's reviews of its locations (KAN-148). Adding, hiding, showing and removing one
 * goes in the audit log, since each changes what customers read about the restaurant (KAN-282).
 */
@Service
public class Reviews {

  private final ReviewRepository reviews;
  private final Locations locations;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param reviews reads and saves reviews
   * @param locations tells whether a location exists
   * @param events publishes the audit events
   * @param clock the time a new review may not be past
   */
  Reviews(
      ReviewRepository reviews,
      Locations locations,
      ApplicationEventPublisher events,
      Clock clock) {
    this.reviews = reviews;
    this.locations = locations;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Pages a location's reviews.
   *
   * @param locationId the location
   * @param includeHidden whether hidden reviews are included
   * @param pageable the page and sort
   * @return one page of reviews
   * @throws DomainException {@code NOT_FOUND} when the tenant has no such active location
   */
  @Transactional(readOnly = true)
  public Page<Review> list(UUID locationId, boolean includeHidden, Pageable pageable) {
    requireLocation(locationId);
    return includeHidden
        ? reviews.findByLocationId(locationId, pageable)
        : reviews.findByLocationIdAndHiddenFalse(locationId, pageable);
  }

  /**
   * Reads one of a location's reviews, hidden or not.
   *
   * @param locationId the location
   * @param reviewId the review
   * @return the review
   * @throws DomainException {@code NOT_FOUND} when the tenant has no such active location or it has
   *     no such review
   */
  @Transactional(readOnly = true)
  public Review get(UUID locationId, UUID reviewId) {
    return find(locationId, reviewId);
  }

  /**
   * Adds a review to a location.
   *
   * @param locationId the location
   * @param reviewerName who wrote it
   * @param rating stars from 1 to 5
   * @param body what they wrote
   * @param reviewedAt when they wrote it; not in the future, or the review would stay on top of the
   *     list until then
   * @param source where they posted it
   * @return the saved review
   * @throws DomainException {@code NOT_FOUND} when the tenant has no such active location, and
   *     {@code VALIDATION_FAILED} when a detail is missing or out of range
   */
  @Transactional
  public Review add(
      UUID locationId,
      String reviewerName,
      Integer rating,
      String body,
      Instant reviewedAt,
      ReviewSource source) {
    requireLocation(locationId);
    Review review = new Review(locationId, reviewerName, rating, body, reviewedAt, source);
    if (reviewedAt.isAfter(clock.instant())) {
      throw new DomainException(
          PlatformErrorCode.VALIDATION_FAILED, "reviewedAt must not be in the future.");
    }
    Review saved = reviews.saveAndFlush(review);
    audit("REVIEW_ADDED", saved);
    return saved;
  }

  /**
   * Hides a review from the public list or shows it again.
   *
   * @param locationId the location
   * @param reviewId the review
   * @param precondition the version the caller last read
   * @param hidden whether to hide it, or {@code null} to leave it as it is
   * @return the saved review
   * @throws DomainException {@code NOT_FOUND} when the tenant has no such active location or it has
   *     no such review, and {@code PRECONDITION_FAILED} when it changed since the caller read it
   */
  @Transactional
  public Review update(UUID locationId, UUID reviewId, IfMatch precondition, Boolean hidden) {
    Review review = find(locationId, reviewId);
    precondition.check(review.getVersion());
    if (hidden != null && hidden != review.isHidden()) {
      review.setHidden(hidden);
      audit(hidden ? "REVIEW_HIDDEN" : "REVIEW_SHOWN", review);
    }
    return reviews.saveAndFlush(review);
  }

  /**
   * Removes a review.
   *
   * @param locationId the location
   * @param reviewId the review
   * @throws DomainException {@code NOT_FOUND} when the tenant has no such active location or it has
   *     no such review
   */
  @Transactional
  public void remove(UUID locationId, UUID reviewId) {
    Review review = find(locationId, reviewId);
    reviews.delete(review);
    audit("REVIEW_REMOVED", review);
  }

  /** Names the review by its stars and source, never by its writer or their words. */
  private void audit(String action, Review review) {
    events.publishEvent(
        new AuditEvent(
                action, AuditEvent.Outcome.SUCCESS, null, "review", review.getId().toString())
            .withDetail(
                "%d of 5 stars, from %s, written %s"
                    .formatted(review.getRating(), review.getSource(), review.getReviewedAt())));
  }

  /** The review of an active location, or {@code NOT_FOUND}. */
  private Review find(UUID locationId, UUID reviewId) {
    requireLocation(locationId);
    return reviews
        .findByIdAndLocationId(reviewId, locationId)
        .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such review."));
  }

  /** Refuses a location the tenant does not have or has archived. */
  private void requireLocation(UUID locationId) {
    if (!locations.isActive(locationId)) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such location.");
    }
  }
}
