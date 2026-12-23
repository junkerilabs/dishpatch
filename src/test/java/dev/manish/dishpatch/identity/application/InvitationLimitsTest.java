package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import java.net.URI;
import java.time.Duration;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

class InvitationLimitsTest {

  private final InvitationLimits limits =
      new InvitationLimits(
          new InvitationProperties(
              URI.create("https://shop.test/invite"), Duration.ofDays(7), 2, 1));

  @Test
  void invitations_pastTheRestaurantsDay_areRefused_whileOtherRestaurantsGoOn() {
    UUID tenant = UUID.randomUUID();
    limits.takeInvitation(tenant, false);
    limits.takeInvitation(tenant, false);

    assertLimited(() -> limits.takeInvitation(tenant, false));
    assertThatCode(() -> limits.takeInvitation(UUID.randomUUID(), false))
        .doesNotThrowAnyException();
  }

  @Test
  void operatorOnboarding_hasItsOwnDay() {
    UUID tenant = UUID.randomUUID();
    limits.takeInvitation(tenant, false);
    limits.takeInvitation(tenant, false);

    // The restaurant's own staff have used their day; an operator can still invite its owner.
    assertThatCode(() -> limits.takeInvitation(tenant, true)).doesNotThrowAnyException();
  }

  @Test
  void resends_pastTheHourlyCap_areRefused_perInvitation() {
    UUID invited = UUID.randomUUID();
    limits.takeResend(invited);

    assertLimited(() -> limits.takeResend(invited));
    assertThatCode(() -> limits.takeResend(UUID.randomUUID())).doesNotThrowAnyException();
  }

  private static void assertLimited(ThrowingCallable call) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(IdentityErrorCode.INVITATION_RATE_LIMITED));
  }
}
