package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.OperatorProfile;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.time.Clock;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.annotation.Transactional;

/** Reads the platform's operators for the console (KAN-321). */
public class OperatorDirectory {

  private final OperatorRepository operators;
  private final Clock clock;

  /**
   * Creates the reader.
   *
   * @param operators the operator table
   * @param clock the time locks and sessions are checked against
   */
  public OperatorDirectory(OperatorRepository operators, Clock clock) {
    this.operators = operators;
    this.clock = clock;
  }

  /**
   * Pages the operators.
   *
   * @param pageable the page, with its order
   * @return one page of operators
   */
  @Transactional(readOnly = true)
  public Page<OperatorProfile> list(Pageable pageable) {
    return operators.findProfiles(null, clock.instant(), pageable);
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
    return operators.findProfiles(operatorId, clock.instant(), Pageable.ofSize(1)).stream()
        .findFirst()
        .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such operator."));
  }
}
