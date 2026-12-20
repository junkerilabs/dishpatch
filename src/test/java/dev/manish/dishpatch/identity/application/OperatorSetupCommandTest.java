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
    Path secret = Files.writeString(dir.resolve("password"), "a long passphrase\n");
    given(setup.create("ops@example.com", "Ops", "a long passphrase", true))
        .willReturn(new Operator("ops@example.com", "{noop}x", "Ops"));

    command(new OperatorSetupProperties("ops@example.com", "Ops", secret, true), null)
        .run(new DefaultApplicationArguments());

    verify(setup).create("ops@example.com", "Ops", "a long passphrase", true);
    verify(context).close();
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
    Console console = mock();
    given(console.readPassword(anyString(), any(Object[].class)))
        .willReturn(
            "first one".toCharArray(),
            "first one".toCharArray(),
            "first one".toCharArray(),
            "other".toCharArray());

    OperatorSetupCommand command = command(properties(null), console);

    assertThat(command.password()).isEqualTo("first one");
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
    return new OperatorSetupProperties("ops@example.com", "Ops", file, false);
  }
}
