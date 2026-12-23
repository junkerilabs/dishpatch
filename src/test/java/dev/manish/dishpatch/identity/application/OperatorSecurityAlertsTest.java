package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.serializer.Jackson3Serializer;
import com.github.kagkarlsson.scheduler.task.SchedulableInstance;
import dev.manish.dishpatch.identity.application.OperatorSecurityAlerts.OperatorAlert;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorAuditEvent;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.AuditEvent.Outcome;
import dev.manish.dishpatch.support.TestData;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(OutputCaptureExtension.class)
class OperatorSecurityAlertsTest {

  private static final Instant NOW = Instant.parse("2026-12-22T10:15:30Z");

  private final SchedulerClient scheduler = mock();
  private final OperatorRepository operators = mock();
  private final OperatorSecurityAlerts alerts =
      new OperatorSecurityAlerts(scheduler, operators, Clock.fixed(NOW, ZoneOffset.UTC));

  private final Operator first = operator(OperatorRole.ADMIN);
  private final Operator second = operator(OperatorRole.ADMIN);
  private final Operator support = operator(OperatorRole.SUPPORT);

  @BeforeEach
  void twoActiveAdminsAndSupport() {
    given(operators.findByStatusAndRole(UserStatus.ACTIVE, OperatorRole.ADMIN))
        .willReturn(List.of(first, second));
    given(operators.findById(any()))
        .willAnswer(call ->
            Stream.of(first, second, support)
                .filter(operator -> operator.getId().equals(call.getArgument(0)))
                .findFirst());
  }

  @ParameterizedTest
  @CsvSource({
    "OPERATOR_TOTP_ENROLLED, SUCCESS",
    "OPERATOR_TOTP_RESET, SUCCESS",
    "OPERATOR_TOTP_RESET_BREAK_GLASS, SUCCESS",
    "OPERATOR_RECOVERY_CODE_USED, SUCCESS",
    "OPERATOR_CREATED, SUCCESS",
    "OPERATOR_REFRESH_WITHOUT_SECOND_STEP, DENIED",
    "OPERATOR_REFRESH_WITHOUT_AUTHENTICATOR, DENIED"
  })
  void alertedAction_logsTheMarkerAndEmailsTheActiveAdmins(
      String action, Outcome outcome, CapturedOutput output) {
    UUID operatorId = first.getId();

    alerts.onOperatorAuditEvent(onOperator(action, outcome, operatorId));

    assertThat(output)
        .contains(
            "OPERATOR_SECURITY_ALERT action=%s operator=%s actor=%s"
                .formatted(action, operatorId, operatorId));
    List<OperatorAlert> scheduled = scheduled(2);
    assertThat(scheduled)
        .extracting(OperatorAlert::recipientId)
        .containsExactlyInAnyOrder(first.getId(), second.getId());
    assertThat(scheduled)
        .allSatisfy(alert -> {
          assertThat(alert.action()).isEqualTo(action);
          assertThat(alert.operatorId()).isEqualTo(operatorId);
          assertThat(alert.at()).isEqualTo(NOW);
        });
  }

  @ParameterizedTest
  @CsvSource({
    "OPERATOR_TOTP_RESET, DENIED",
    "OPERATOR_TOTP_ENROLMENT_FAILED, FAILURE",
    "OPERATOR_SIGN_IN_SUCCEEDED, SUCCESS",
    "OPERATOR_PASSWORD_ACCEPTED, SUCCESS",
    "OPERATOR_SECOND_STEP_FAILED, FAILURE",
    "OPERATOR_SIGN_IN_FAILED, FAILURE"
  })
  void otherEvents_doNotAlert(String action, Outcome outcome, CapturedOutput output) {
    alerts.onOperatorAuditEvent(onOperator(action, outcome, first.getId()));

    assertThat(output).doesNotContain(OperatorSecurityAlerts.LOG_MARKER);
    verify(scheduler, never()).scheduleIfNotExists(any(SchedulableInstance.class));
  }

  @Test
  void lockout_findsTheOperatorByTheEmailItNames(CapturedOutput output) {
    given(operators.findByEmail(second.getEmail())).willReturn(Optional.of(second));

    alerts.onOperatorAuditEvent(
        new OperatorAuditEvent(
            new AuditEvent("OPERATOR_LOCKED", Outcome.SUCCESS, null, "email", second.getEmail()),
            null));

    assertThat(output)
        .contains(
            "OPERATOR_SECURITY_ALERT action=OPERATOR_LOCKED operator=%s actor=-"
                .formatted(second.getId()));
    assertThat(scheduled(2)).allMatch(alert -> second.getId().equals(alert.operatorId()));
  }

  @Test
  void alertOnSupportOperator_goesToTheAdminsAndThatOperatorOnly() {
    alerts.onOperatorAuditEvent(
        onOperator("OPERATOR_TOTP_RESET", Outcome.SUCCESS, support.getId()));

    assertThat(scheduled(3))
        .extracting(OperatorAlert::recipientId)
        .containsExactlyInAnyOrder(first.getId(), second.getId(), support.getId());
  }

  @Test
  void taskData_asStored_holdsNoAddress() {
    alerts.onOperatorAuditEvent(
        onOperator("OPERATOR_TOTP_ENROLLED", Outcome.SUCCESS, first.getId()));

    // What the scheduler writes to scheduled_tasks, with the serializer it is built with.
    Jackson3Serializer serializer = new Jackson3Serializer();
    assertThat(scheduled(2))
        .allSatisfy(alert -> {
          String stored = new String(serializer.serialize(alert), StandardCharsets.UTF_8);
          assertThat(stored)
              .contains(alert.operatorId().toString())
              .doesNotContain(first.getEmail())
              .doesNotContain(second.getEmail())
              .doesNotContain("@");
        });
  }

  @Test
  void alertForAnUnknownOperator_isLoggedButNotEmailed(CapturedOutput output) {
    alerts.onOperatorAuditEvent(
        new OperatorAuditEvent(
            new AuditEvent("OPERATOR_LOCKED", Outcome.SUCCESS, null, "email", TestData.email()),
            null));

    assertThat(output).contains("OPERATOR_SECURITY_ALERT action=OPERATOR_LOCKED operator=-");
    verify(scheduler, never()).scheduleIfNotExists(any(SchedulableInstance.class));
  }

  @Test
  void describe_coversEveryAlertedActionOnly() {
    assertThat(OperatorSecurityAlerts.describe(OperatorAuthenticatorReset.ACTION))
        .hasValueSatisfying(text -> assertThat(text).contains("break-glass"));
    assertThat(OperatorSecurityAlerts.describe("OPERATOR_SIGN_IN_SUCCEEDED")).isEmpty();
  }

  private static OperatorAuditEvent onOperator(String action, Outcome outcome, UUID operatorId) {
    return new OperatorAuditEvent(
        new AuditEvent(action, outcome, operatorId, "operator", operatorId.toString()), operatorId);
  }

  @SuppressWarnings("unchecked")
  private List<OperatorAlert> scheduled(int count) {
    ArgumentCaptor<SchedulableInstance<OperatorAlert>> captor =
        ArgumentCaptor.forClass(SchedulableInstance.class);
    verify(scheduler, times(count)).scheduleIfNotExists(captor.capture());
    return captor.getAllValues().stream()
        .map(instance -> instance.getTaskInstance().getData())
        .toList();
  }

  private static Operator operator(OperatorRole role) {
    Operator operator = new Operator(TestData.email(), "{noop}x", TestData.fullName(), role);
    ReflectionTestUtils.setField(operator, "id", UUID.randomUUID());
    return operator;
  }
}
