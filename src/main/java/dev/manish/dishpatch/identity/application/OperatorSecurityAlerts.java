package dev.manish.dishpatch.identity.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorAuditEvent;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.AuditEvent.Outcome;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.annotation.Transactional;

/**
 * Raises an alert for the security-sensitive operator events (KAN-243, KAN-242): an authenticator
 * set up or reset, a recovery code used, a lockout, a new operator, and a session refused for
 * missing the second step.
 *
 * <p>Each alert is one {@code WARN} line that starts with {@value #LOG_MARKER}, for the hosted
 * monitoring to alert on (KAN-169), and one email to each active operator, scheduled as a
 * side-effect task in the transaction that recorded the event (ADR 0013). The task data holds ids
 * only; {@link OperatorAlertEmails} loads the names and addresses when the task runs. Other
 * operator events, such as a wrong password, are left to the platform audit log.
 */
public class OperatorSecurityAlerts {

  /** The task that emails one operator about one alert. */
  public static final TaskDescriptor<OperatorAlert> TASK =
      TaskDescriptor.of("identity-operator-security-alert", OperatorAlert.class);

  /** The text every alert line in the log starts with. */
  public static final String LOG_MARKER = "OPERATOR_SECURITY_ALERT";

  private static final Logger LOG = LoggerFactory.getLogger(OperatorSecurityAlerts.class);

  /** The alerted actions, each with the outcome that raises it and what it means to a reader. */
  private static final Map<String, Alert> ALERTS =
      Map.of(
          "OPERATOR_TOTP_ENROLLED",
          new Alert(Outcome.SUCCESS, "set up an authenticator app"),
          "OPERATOR_TOTP_RESET",
          new Alert(Outcome.SUCCESS, "had their authenticator app reset by another operator"),
          OperatorAuthenticatorReset.ACTION,
          new Alert(
              Outcome.SUCCESS,
              "had their authenticator app reset with the break-glass command on the server"),
          "OPERATOR_RECOVERY_CODE_USED",
          new Alert(Outcome.SUCCESS, "signed in with a recovery code"),
          "OPERATOR_LOCKED",
          new Alert(Outcome.SUCCESS, "was locked out after too many wrong passwords or codes"),
          "OPERATOR_CREATED",
          new Alert(Outcome.SUCCESS, "was added as a platform operator"),
          "OPERATOR_REFRESH_WITHOUT_SECOND_STEP",
          new Alert(
              Outcome.DENIED,
              "had a session refused because it never passed the authenticator app step"),
          "OPERATOR_REFRESH_WITHOUT_AUTHENTICATOR",
          new Alert(
              Outcome.DENIED,
              "had a session refused because they have no confirmed authenticator app"));

  private final SchedulerClient scheduler;
  private final OperatorRepository operators;
  private final Clock clock;

  /**
   * Creates the alerts.
   *
   * @param scheduler db-scheduler's client
   * @param operators the operator table, for the operator an event names and the recipients
   * @param clock the time source
   */
  public OperatorSecurityAlerts(
      SchedulerClient scheduler, OperatorRepository operators, Clock clock) {
    this.scheduler = scheduler;
    this.operators = operators;
    this.clock = clock;
  }

  /**
   * Raises the alert for an operator event, when it is one that alerts. Runs in the publisher's
   * transaction, or in its own when there is none.
   *
   * @param event what happened, and to which operator
   */
  @EventListener
  @Transactional
  public void onOperatorAuditEvent(OperatorAuditEvent event) {
    AuditEvent audit = event.event();
    Alert alert = ALERTS.get(audit.action());
    if (alert == null || alert.outcome() != audit.outcome()) {
      return;
    }
    UUID operatorId = subject(audit).orElse(null);
    LOG.warn(
        "{} action={} operator={} actor={}",
        LOG_MARKER,
        audit.action(),
        orDash(operatorId),
        orDash(audit.actorId()));
    if (operatorId == null) {
      return;
    }
    Instant at = clock.instant();
    for (Operator recipient : recipients(operatorId)) {
      OperatorAlert data =
          new OperatorAlert(
              audit.action(),
              operatorId,
              audit.actorId(),
              recipient.getId(),
              at,
              RequestIdTaskData.currentRequestId());
      scheduler.scheduleIfNotExists(
          TASK.instance(
                  "%s:%s:%s:%d"
                      .formatted(audit.action(), operatorId, recipient.getId(), at.toEpochMilli()))
              .data(data)
              .scheduledTo(at));
    }
  }

  /**
   * Who hears about an event: the active admins, who can act on it, and the operator it happened
   * to, who can tell whether it was them.
   */
  private Collection<Operator> recipients(UUID operatorId) {
    Map<UUID, Operator> recipients = new LinkedHashMap<>();
    operators
        .findByStatusAndRole(UserStatus.ACTIVE, OperatorRole.ADMIN)
        .forEach(admin -> recipients.put(admin.getId(), admin));
    operators
        .findById(operatorId)
        .filter(subject -> subject.getStatus() == UserStatus.ACTIVE)
        .ifPresent(subject -> recipients.putIfAbsent(subject.getId(), subject));
    return recipients.values();
  }

  /**
   * What an alerted action means, as a phrase that follows the operator's name.
   *
   * @param action the audit action
   * @return the phrase, or empty when the action does not alert
   */
  static Optional<String> describe(String action) {
    return Optional.ofNullable(ALERTS.get(action)).map(Alert::description);
  }

  /**
   * The operator an event is about: its target, named by id or, for a lockout, by email.
   *
   * @param audit the event
   * @return the operator's id, or empty when the event names none that exists
   */
  private Optional<UUID> subject(AuditEvent audit) {
    if (audit.targetId() == null) {
      return Optional.empty();
    }
    return switch (audit.targetType()) {
      case "operator" -> Optional.of(UUID.fromString(audit.targetId()));
      case "email" -> operators.findByEmail(audit.targetId()).map(Operator::getId);
      case null, default -> Optional.empty();
    };
  }

  private static String orDash(UUID id) {
    return id == null ? "-" : id.toString();
  }

  /**
   * An alerted action.
   *
   * @param outcome the outcome that raises the alert
   * @param description what it means, as a phrase that follows the operator's name
   */
  private record Alert(Outcome outcome, String description) {}

  /**
   * The data of an operator alert email task: ids only, never an address.
   *
   * @param action the audit action that raised the alert
   * @param operatorId the operator it happened to
   * @param actorId the operator who did it, or {@code null} when nobody signed in did
   * @param recipientId the operator to write to
   * @param at when it happened
   * @param requestId the request that raised the alert, for its log lines
   */
  public record OperatorAlert(
      String action, UUID operatorId, UUID actorId, UUID recipientId, Instant at, String requestId)
      implements RequestIdTaskData {}
}
