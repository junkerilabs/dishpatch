package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorAuditEvent;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.shared.security.AuditEvent;
import java.util.Objects;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates a platform operator from the setup command (KAN-164). It refuses when an operator already
 * exists, unless forced, so the command cannot quietly add accounts to a running platform.
 */
public class OperatorSetup {

  private final OperatorRepository operators;
  private final PasswordPolicy passwordPolicy;
  private final PasswordEncoder passwordEncoder;
  private final ApplicationEventPublisher events;

  /**
   * Creates the use case.
   *
   * @param operators the operator table
   * @param passwordPolicy the password rules tenant users follow too
   * @param passwordEncoder hashes the password
   * @param events where the audit event is published
   */
  public OperatorSetup(
      OperatorRepository operators,
      PasswordPolicy passwordPolicy,
      PasswordEncoder passwordEncoder,
      ApplicationEventPublisher events) {
    this.operators = operators;
    this.passwordPolicy = passwordPolicy;
    this.passwordEncoder = passwordEncoder;
    this.events = events;
  }

  /**
   * Creates an operator.
   *
   * @param email the operator's email
   * @param name the name people read
   * @param password the password; checked against the password rules
   * @param force create one even when operators exist
   * @param role what the operator may do, or {@code null} for {@code ADMIN} when this is the first
   *     operator and {@code SUPPORT} otherwise (KAN-242)
   * @return the new operator
   * @throws IllegalStateException when an operator exists and {@code force} is off
   */
  @Transactional
  public Operator create(
      String email, String name, String password, boolean force, OperatorRole role) {
    boolean first = !operators.existsBy();
    if (!force && !first) {
      throw new IllegalStateException(
          """
          An operator already exists; run with dishpatch.operator-setup.force=true to add \
          another\
          """);
    }
    passwordPolicy.check(password);
    Operator operator =
        operators.saveAndFlush(
            new Operator(
                email,
                passwordEncoder.encode(password),
                name,
                Objects.requireNonNullElse(
                    role, first ? OperatorRole.ADMIN : OperatorRole.SUPPORT)));
    events.publishEvent(
        new OperatorAuditEvent(
            new AuditEvent(
                "OPERATOR_CREATED",
                AuditEvent.Outcome.SUCCESS,
                null,
                "operator",
                operator.getId().toString()),
            null));
    return operator;
  }
}
