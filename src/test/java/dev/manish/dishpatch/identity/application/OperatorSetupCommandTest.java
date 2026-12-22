package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.support.TestData;
import java.io.Console;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.context.ConfigurableApplicationContext;

class OperatorSetupCommandTest {

  private final OperatorSetup setup = mock();
  private final ConfigurableApplicationContext context = mock();

  @Test
  void run_readsThePasswordFileCreatesTheOperatorAndStops(@TempDir Path dir) throws Exception {
    String email = TestData.email();
    String name = TestData.fullName();
    String password = TestData.password();
    Path secret = Files.writeString(dir.resolve("password"), "%s%n".formatted(password));
    given(setup.create(email, name, password, true, OperatorRole.BILLING))
        .willReturn(new Operator(email, "{noop}x", name, OperatorRole.ADMIN));

    command(new OperatorSetupProperties(email, name, secret, true, OperatorRole.BILLING), null)
        .run(new DefaultApplicationArguments());

    verify(setup).create(email, name, password, true, OperatorRole.BILLING);
    verify(context).close();
  }

  @Test
  void password_fromFile_keepsSpacesAndDropsOnlyTheFinalLineBreak(@TempDir Path dir)
      throws Exception {
    String password = " %s ".formatted(TestData.password());
    Path secret = Files.writeString(dir.resolve("password"), "%s%n".formatted(password));

    assertThat(command(properties(secret), null).password()).isEqualTo(password);
  }

  @Test
  void password_missingFile_isReported(@TempDir Path dir) {
    OperatorSetupCommand command = command(properties(dir.resolve("missing")), mock(Console.class));

    assertThatThrownBy(command::password).isInstanceOf(UncheckedIOException.class);
  }

  @Test
  void password_withoutFileOrTerminal_isRefused() {
    assertThatIllegalStateException()
        .isThrownBy(() -> command(properties(null), null).password())
        .withMessageContaining("password-file");
  }

  @Test
  void password_typedTwice_mustMatch() {
    String typed = TestData.password();
    Console console = mock();
    given(console.readPassword(anyString(), any(Object[].class)))
        .willReturn(
            typed.toCharArray(),
            typed.toCharArray(),
            typed.toCharArray(),
            TestData.password().toCharArray());

    OperatorSetupCommand command = command(properties(null), console);

    assertThat(command.password()).isEqualTo(typed);
    assertThatIllegalStateException()
        .isThrownBy(command::password)
        .withMessage("The passwords do not match");
  }

  @Test
  void password_promptClosed_isRefused() {
    OperatorSetupCommand command = command(properties(null), mock(Console.class));

    assertThatIllegalStateException().isThrownBy(command::password);
  }

  private OperatorSetupCommand command(OperatorSetupProperties properties, Console console) {
    return new OperatorSetupCommand(setup, properties, context, console);
  }

  private static OperatorSetupProperties properties(Path file) {
    return new OperatorSetupProperties(TestData.email(), TestData.fullName(), file, false, null);
  }
}
