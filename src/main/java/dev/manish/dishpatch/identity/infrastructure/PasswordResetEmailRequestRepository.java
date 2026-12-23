package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.PasswordResetEmailRequest;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Accepted password reset email requests, for the hourly cap (KAN-251). */
public interface PasswordResetEmailRequestRepository
    extends Repository<PasswordResetEmailRequest, UUID> {

  /**
   * Saves a request.
   *
   * @param request the request
   * @return the saved request
   */
  PasswordResetEmailRequest save(PasswordResetEmailRequest request);

  /**
   * Counts the requests accepted for a user since a time.
   *
   * @param userId the user
   * @param since the start of the window
   * @return the number of requests created after {@code since}
   */
  long countByUserIdAndCreatedAtAfter(UUID userId, Instant since);
}
