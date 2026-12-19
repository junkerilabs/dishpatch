package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class AuditEventTest {

  @Test
  void onUser_namesTheUserAsTarget() {
    UUID userId = UUID.randomUUID();

    AuditEvent event = AuditEvent.onUser("PASSWORD_CHANGED", userId);

    assertThat(event.outcome()).isEqualTo(AuditEvent.Outcome.SUCCESS);
    assertThat(event.actorId()).isNull();
    assertThat(event.targetType()).isEqualTo("user");
    assertThat(event.targetId()).isEqualTo(userId.toString());
  }

  @Test
  void action_mustBeUpperSnakeCase() {
    assertThatIllegalArgumentException()
        .isThrownBy(
            () -> new AuditEvent("roleGranted", AuditEvent.Outcome.SUCCESS, null, null, null));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new AuditEvent("AB", AuditEvent.Outcome.SUCCESS, null, null, null));
  }

  @Test
  void actionAndOutcome_areRequired() {
    assertThatNullPointerException()
        .isThrownBy(() -> new AuditEvent(null, AuditEvent.Outcome.SUCCESS, null, null, null));
    assertThatNullPointerException()
        .isThrownBy(() -> new AuditEvent("SIGN_IN_FAILED", null, null, null, null));
  }
}
