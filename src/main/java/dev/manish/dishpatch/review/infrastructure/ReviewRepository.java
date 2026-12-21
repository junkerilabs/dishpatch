package dev.manish.dishpatch.review.infrastructure;

import dev.manish.dishpatch.review.domain.Review;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.Repository;

/** Reads and saves the current tenant's reviews. */
public interface ReviewRepository extends Repository<Review, UUID> {

  /**
   * Saves a review and writes it now, so the returned review carries its new version.
   *
   * @param review the review
   * @return the saved review
   */
  Review saveAndFlush(Review review);

  /**
   * Pages a location's reviews, hidden ones included.
   *
   * @param locationId the location
   * @param pageable the page and sort
   * @return one page of reviews
   */
  Page<Review> findByLocationId(UUID locationId, Pageable pageable);

  /**
   * Pages a location's visible reviews.
   *
   * @param locationId the location
   * @param pageable the page and sort
   * @return one page of reviews
   */
  Page<Review> findByLocationIdAndHiddenFalse(UUID locationId, Pageable pageable);

  /**
   * Reads one of a location's reviews.
   *
   * @param id the review id
   * @param locationId the location it must belong to
   * @return the review, or empty if the location has no such review
   */
  Optional<Review> findByIdAndLocationId(UUID id, UUID locationId);

  /**
   * Removes a review.
   *
   * @param review the review
   */
  void delete(Review review);
}
