package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.Operator;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Platform operators' sign-in lockout (KAN-155). Each change loads the operator with a write lock
 * first, so two parallel attempts cannot lose a count; the backoff itself lives in {@link
 * Operator}. Callers run these inside a transaction.
 */
@Component
public class OperatorLockouts {

  private final OperatorRepository operators;

  /**
   * Creates the lockout writer.
   *
   * @param operators the operator table
   */
  OperatorLockouts(OperatorRepository operators) {
    this.operators = operators;
  }

  /**
   * Counts a wrong password for the operator a sign-in named, and locks the account once the count
   * reaches the threshold.
   *
   * @param email the email, already normalized
   * @param now the time of the attempt
   * @param threshold the count at which the first lock starts
   * @param firstLock how long the first lock lasts
   * @param maxLock the longest lock
   * @return the count of wrong passwords after this one, or empty when no operator has the email or
   *     the operator is still locked, so guessing during a lock neither counts nor stretches it
   *     (KAN-240)
   */
  public Optional<Integer> recordFailure(
      String email, Instant now, int threshold, Duration firstLock, Duration maxLock) {
    return operators
        .findLockedByEmail(email)
        .filter(operator -> operator.getLockedUntil().filter(now::isBefore).isEmpty())
        .map(operator -> operator.recordWrongPassword(now, threshold, firstLock, maxLock));
  }

  /**
   * Clears the count and any lock after a successful sign-in.
   *
   * @param operatorId the operator
   * @return the rows changed: 1 when there was something to clear, otherwise 0
   */
  public int clear(UUID operatorId) {
    return operators
        .findLockedById(operatorId)
        .map(operator -> operator.clearWrongPasswords() ? 1 : 0)
        .orElse(0);
  }
}
