package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorProfile;
import dev.manish.dishpatch.identity.infrastructure.OperatorRefreshTokenRepository;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.identity.infrastructure.OperatorTotpEnrolmentRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.annotation.Transactional;

/** Reads the platform's operators for the console (KAN-321). */
public class OperatorDirectory {

  private final OperatorRepository operators;
  private final OperatorTotpEnrolmentRepository enrolments;
  private final OperatorRefreshTokenRepository refreshTokens;
  private final Clock clock;

  /**
   * Creates the reader.
   *
   * @param operators the operator table
   * @param enrolments says who has an authenticator
   * @param refreshTokens says who is signed in
   * @param clock the time locks and sessions are checked against
   */
  public OperatorDirectory(
      OperatorRepository operators,
      OperatorTotpEnrolmentRepository enrolments,
      OperatorRefreshTokenRepository refreshTokens,
      Clock clock) {
    this.operators = operators;
    this.enrolments = enrolments;
    this.refreshTokens = refreshTokens;
    this.clock = clock;
  }

  /**
   * Pages the operators, in three queries whatever the size of the page.
   *
   * @param pageable the page, with its order
   * @return one page of operators
   */
  @Transactional(readOnly = true)
  public Page<OperatorProfile> list(Pageable pageable) {
    Page<Operator> page = operators.findAll(pageable);
    List<UUID> ids = page.map(Operator::getId).getContent();
    Instant now = clock.instant();
    Set<UUID> withAuthenticator = enrolments.findOperatorIdsWithAuthenticator(ids);
    Set<UUID> signedIn = refreshTokens.findSignedInOperatorIds(ids, now);
    return page.map(operator ->
        new OperatorProfile(
            operator,
            now,
            withAuthenticator.contains(operator.getId()),
            signedIn.contains(operator.getId())));
  }

  /**
   * Reads one operator.
   *
   * @param operatorId the operator
   * @return the operator
   * @throws DomainException with {@code NOT_FOUND} for an unknown operator
   */
  @Transactional(readOnly = true)
  public OperatorProfile get(UUID operatorId) {
    Operator operator =
        operators
            .findById(operatorId)
            .orElseThrow(
                () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such operator."));
    Instant now = clock.instant();
    return new OperatorProfile(
        operator,
        now,
        enrolments.existsByOperatorIdAndConfirmedAtIsNotNull(operatorId),
        !refreshTokens.findSignedInOperatorIds(List.of(operatorId), now).isEmpty());
  }
}
