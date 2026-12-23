package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import dev.manish.dishpatch.identity.application.OperatorAuthenticatorReset.Result;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.support.TestData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;

@ExtendWith(OutputCaptureExtension.class)
class OperatorAuthenticatorResetCommandTest {

  private final OperatorAuthenticatorReset reset = mock();
  private final ConfigurableApplicationContext context = mock();

  @Test
  void run_resetsTheOperatorSaysWhatItDidAndStops(CapturedOutput output) {
    String email = TestData.email();
    given(reset.reset(email))
        .willReturn(
            new Result(
                new Operator(email, "{noop}x", TestData.fullName(), OperatorRole.SUPPORT),
                true,
                true));

    command(email).run(new DefaultApplicationArguments());

    verify(reset).reset(email);
    verify(context).close();
    assertThat(output)
        .contains("Reset the authenticator of platform operator")
        .contains("authenticator removed: true")
        .contains("lockout cleared: true");
  }

  @Test
  void run_unknownEmail_failsWithoutStoppingQuietly() {
    String email = TestData.email();
    given(reset.reset(email))
        .willThrow(new IllegalStateException("No platform operator has the email"));

    OperatorAuthenticatorResetCommand command = command(email);

    assertThatIllegalStateException()
        .isThrownBy(() -> command.run(new DefaultApplicationArguments()))
        .withMessageContaining("No platform operator");
    verify(context, never()).close();
  }

  private OperatorAuthenticatorResetCommand command(String email) {
    return new OperatorAuthenticatorResetCommand(
        reset, new OperatorAuthenticatorResetProperties(email), context);
  }
}
