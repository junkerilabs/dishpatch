package dev.manish.dishpatch.identity.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorAuditEvent;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Adds platform operators by invitation (KAN-321). An administrator names the person and their
 * role; the person chooses their own password through a one-time emailed link, so no administrator
 * ever knows it, and then sets up an authenticator at their first sign-in.
 *
 * <p>Adding someone alerts every active administrator ({@link OperatorSecurityAlerts}), and each
 * step is in the platform audit log.
 */
public class OperatorInvitations {

  /** The task that emails a new operator their link. */
  public static final TaskDescriptor<OperatorInvitation> TASK =
      TaskDescriptor.of("identity-operator-invitation-email", OperatorInvitation.class);

  private static final String PASSWORD_RESET = "OPERATOR_PASSWORD_RESET";
  private static final String EMAIL_CONSTRAINT = "uq_platform_operators_email";

  private final OperatorRepository operators;
  private final OperatorLifecycle lifecycle;
  private final PasswordPolicy passwordPolicy;
  private final PasswordEncoder passwordEncoder;
  private final OperatorInvitationProperties properties;
  private final SchedulerClient scheduler;
  private final ApplicationEventPublisher events;
  private final TransactionTemplate transactions;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param operators the operator table
   * @param lifecycle checks that the acting administrator may still act
   * @param passwordPolicy the rules a new password must meet
   * @param passwordEncoder hashes passwords
   * @param properties the console page the emailed link opens
   * @param scheduler db-scheduler's client, for the email task
   * @param events where audit events are published
   * @param transactions runs each action's writes
   * @param clock the time source
   */
  @SuppressWarnings("ParameterNumber") // skipcq: JAVA-R1000 the use case's collaborators
  public OperatorInvitations(
      OperatorRepository operators,
      OperatorLifecycle lifecycle,
      PasswordPolicy passwordPolicy,
      PasswordEncoder passwordEncoder,
      OperatorInvitationProperties properties,
      SchedulerClient scheduler,
      ApplicationEventPublisher events,
      TransactionTemplate transactions,
      Clock clock) {
    this.operators = operators;
    this.lifecycle = lifecycle;
    this.passwordPolicy = passwordPolicy;
    this.passwordEncoder = passwordEncoder;
    this.properties = properties;
    this.scheduler = scheduler;
    this.events = events;
    this.transactions = transactions;
    this.clock = clock;
  }

  /**
   * Adds an operator and emails them a link to choose their password. The account, its audit entry
   * and the email task are saved together.
   *
   * @param actorId the administrator adding them
   * @param email the email they will sign in with
   * @param name the name people read
   * @param role what they may do
   * @return the new operator
   * @throws DomainException with {@code USER_ALREADY_EXISTS} for a taken email, or {@code
   *     OPERATOR_INVITATIONS_NOT_CONFIGURED} without a page to link to
   */
  public Operator invite(UUID actorId, String email, String name, OperatorRole role) {
    requireAllowed(actorId);
    // Nobody knows this password, so the account cannot sign in until the link sets one.
    Operator invited =
        new Operator(email, passwordEncoder.encode(OpaqueTokens.generate()), name, role);
    invited.markInvited(clock.instant());
    return transactions.execute(status -> {
      Operator saved =
          UniqueConstraints.save(
              () -> operators.saveAndFlush(invited),
              EMAIL_CONSTRAINT,
              () ->
                  new DomainException(
                      IdentityErrorCode.USER_ALREADY_EXISTS, "An operator with this email exists"));
      scheduleEmail(saved.getId());
      events.publishEvent(
          OperatorAuditEvent.onOperator("OPERATOR_CREATED", actorId, saved.getId())
              .withDetail("Role: %s".formatted(role)));
      return saved;
    });
  }

  /**
   * Emails a new link to an operator who has not chosen a password yet; the one before stops
   * working at once.
   *
   * @param actorId the administrator resending it
   * @param operatorId the invited operator
   * @throws DomainException with {@code NOT_FOUND} for an unknown operator, or {@code
   *     INVITATION_NOT_PENDING} once they chose a password or while they are disabled
   */
  public void resend(UUID actorId, UUID operatorId) {
    requireAllowed(actorId);
    transactions.executeWithoutResult(status -> {
      Operator invited =
          operators
              .findLockedById(operatorId)
              .orElseThrow(
                  () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such operator."));
      if (invited.getStatus() != UserStatus.ACTIVE) {
        throw new DomainException(
            IdentityErrorCode.INVITATION_NOT_PENDING,
            "The operator is disabled. Enable them before sending another link.");
      }
      if (invited.getInvitedAt().isEmpty()) {
        throw new DomainException(
            IdentityErrorCode.INVITATION_NOT_PENDING, "The operator already chose a password");
      }
      invited.withdrawInvitationLink();
      operators.saveAndFlush(invited);
      scheduleEmail(operatorId);
      events.publishEvent(
          OperatorAuditEvent.onOperator("OPERATOR_INVITATION_RESENT", actorId, operatorId));
    });
  }

  /**
   * Emails another operator a link to choose a new password, so nobody else ever knows it. Until
   * they do, they cannot sign in, and a lost link is sent again with {@link #resend}.
   *
   * @param actorId the administrator doing the reset
   * @param operatorId the operator who starts over
   * @param alsoAuthenticator whether their authenticator is reset too
   * @throws DomainException with {@code OPERATOR_SELF_ACTION_NOT_ALLOWED} for the actor's own
   *     account, {@code NOT_FOUND} for an unknown operator, {@code INVITATION_NOT_PENDING} for a
   *     disabled one, or {@code OPERATOR_INVITATIONS_NOT_CONFIGURED} without a page to link to
   */
  public void resetSignIn(UUID actorId, UUID operatorId, boolean alsoAuthenticator) {
    requireAllowed(actorId);
    lifecycle.requireOther(actorId, operatorId, PASSWORD_RESET);
    transactions.executeWithoutResult(status -> {
      lifecycle.requireNewPassword(operatorId, alsoAuthenticator);
      scheduleEmail(operatorId);
      events.publishEvent(
          OperatorAuditEvent.onOperator(PASSWORD_RESET, actorId, operatorId)
              .withDetail("By emailed link"));
      if (alsoAuthenticator) {
        events.publishEvent(
            OperatorAuditEvent.onOperator("OPERATOR_TOTP_RESET", actorId, operatorId));
      }
    });
  }

  /**
   * Sets a new operator's password with the token from their link. It does not sign them in: they
   * sign in with the password and set up their authenticator.
   *
   * @param token the token from the link
   * @param password the chosen password
   * @throws DomainException with {@code INVALID_RESET_TOKEN} when the token is unknown, expired,
   *     used or replaced, or its account is disabled; or a password policy code
   */
  public void accept(String token, String password) {
    String tokenHash = OpaqueTokens.hash(token);
    // Checked before the password rules, which may call the leaked-password service, and again
    // under the row lock, so a link used twice at once sets one password.
    requireUsable(operators.findByInvitationTokenHash(tokenHash));
    passwordPolicy.check(password);
    String passwordHash = passwordEncoder.encode(password);
    transactions.executeWithoutResult(status -> {
      Operator operator = requireUsable(operators.findLockedByInvitationTokenHash(tokenHash));
      operator.changePassword(passwordHash);
      operator.clearWrongPasswords();
      UUID operatorId = operator.getId();
      events.publishEvent(
          OperatorAuditEvent.onOperator("OPERATOR_INVITATION_ACCEPTED", operatorId, operatorId));
    });
  }

  private void requireAllowed(UUID actorId) {
    lifecycle.requireActiveActor(actorId);
    if (!properties.hasPage()) {
      throw new DomainException(
          IdentityErrorCode.OPERATOR_INVITATIONS_NOT_CONFIGURED,
          "Set OPERATOR_INVITATION_URL on the server to the console's page first.");
    }
  }

  private Operator requireUsable(Optional<Operator> invited) {
    Instant now = clock.instant();
    return invited
        .filter(operator -> operator.getStatus() == UserStatus.ACTIVE)
        .filter(operator -> operator.isInvitationUsable(now))
        .orElseThrow(() ->
            new DomainException(
                IdentityErrorCode.INVALID_RESET_TOKEN,
                "This invitation link has expired or was already used. Ask for a new one."));
  }

  private void scheduleEmail(UUID operatorId) {
    Instant now = clock.instant();
    scheduler.scheduleIfNotExists(
        TASK.instance("%s@%d".formatted(operatorId, now.toEpochMilli()))
            .data(new OperatorInvitation(operatorId, RequestIdTaskData.currentRequestId()))
            .scheduledTo(now));
  }

  /**
   * The data of an invitation email task: an id only, never the address or the link.
   *
   * @param operatorId the invited operator
   * @param requestId the request that asked for the email, for its log lines
   */
  public record OperatorInvitation(UUID operatorId, String requestId)
      implements RequestIdTaskData {}
}
