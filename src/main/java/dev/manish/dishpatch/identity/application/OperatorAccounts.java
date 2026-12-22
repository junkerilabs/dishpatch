package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsPasswordService;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Loads platform operators for Spring Security's password check (KAN-155). The loaded account is
 * Spring Security's own {@code User}, named by the operator's id, so the signed-in principal never
 * carries the email. Old password hashes are upgraded on a successful sign-in.
 */
public class OperatorAccounts implements UserDetailsService, UserDetailsPasswordService {

  private final OperatorRepository operators;
  private final Clock clock;
  private final TransactionTemplate transactions;

  /**
   * Creates the loader.
   *
   * @param operators the operator table
   * @param clock the time a lock is checked against
   * @param transactions runs the password upgrade
   */
  public OperatorAccounts(
      OperatorRepository operators, Clock clock, TransactionTemplate transactions) {
    this.operators = operators;
    this.clock = clock;
    this.transactions = transactions;
  }

  @Override
  public UserDetails loadUserByUsername(String email) {
    return operators
        .findByEmail(User.normalizeEmail(email))
        .map(this::toDetails)
        .orElseThrow(() -> new UsernameNotFoundException("No such operator"));
  }

  /**
   * Loads an operator by id, as a refresh does.
   *
   * @param id the operator id
   * @return the account, or empty when there is no such operator
   */
  public Optional<UserDetails> loadById(UUID id) {
    return operators.findById(id).map(this::toDetails);
  }

  @Override
  public UserDetails updatePassword(UserDetails user, String newPassword) {
    return transactions.execute(status -> {
      Operator operator = operators.findById(UUID.fromString(user.getUsername())).orElseThrow();
      operator.changePassword(newPassword);
      return toDetails(operators.saveAndFlush(operator));
    });
  }

  private UserDetails toDetails(Operator operator) {
    return org.springframework.security.core.userdetails.User.withUsername(
            operator.getId().toString())
        .password(operator.getPasswordHash())
        .roles(OperatorRole.OPERATOR.name())
        .disabled(operator.getStatus() != UserStatus.ACTIVE)
        .accountLocked(
            operator.getLockedUntil().filter(until -> until.isAfter(clock.instant())).isPresent())
        .build();
  }
}
