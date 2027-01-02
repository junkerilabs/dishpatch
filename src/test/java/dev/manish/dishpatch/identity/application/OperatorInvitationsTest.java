package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.support.TestData;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.NoOpPasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

class OperatorInvitationsTest {

  private final OperatorRepository operators = mock(OperatorRepository.class);
  private final SchedulerClient scheduler = mock(SchedulerClient.class);

  private OperatorInvitations with(URI page) {
    return new OperatorInvitations(
        operators,
        mock(OperatorLifecycle.class),
        mock(PasswordPolicy.class),
        NoOpPasswordEncoder.getInstance(),
        new OperatorInvitationProperties(page, Duration.ofHours(24)),
        scheduler,
        mock(ApplicationEventPublisher.class),
        mock(TransactionTemplate.class),
        Clock.systemUTC());
  }

  /** An unset setting is no address, and an empty line in the environment file an empty one. */
  @ParameterizedTest
  @NullSource
  @ValueSource(strings = "")
  void withoutConsolePage_nobodyIsInvitedAndNothingIsSent(URI page) {
    OperatorInvitations withoutConsolePage = with(page);

    assertThatThrownBy(() ->
            withoutConsolePage.invite(
                UUID.randomUUID(), TestData.email(), TestData.fullName(), OperatorRole.SUPPORT))
        .hasMessageContaining("OPERATOR_INVITATION_URL");
    assertThatThrownBy(() -> withoutConsolePage.resend(UUID.randomUUID(), UUID.randomUUID()))
        .hasMessageContaining("OPERATOR_INVITATION_URL");
    assertThatThrownBy(
            () -> withoutConsolePage.resetSignIn(UUID.randomUUID(), UUID.randomUUID(), false))
        .hasMessageContaining("OPERATOR_INVITATION_URL");

    verifyNoInteractions(operators, scheduler);
  }
}
