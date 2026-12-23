package dev.manish.dishpatch.identity.application;

import java.io.Console;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * The first-operator command (KAN-164), run once in a new environment with the {@code
 * create-operator} profile. It reads the password from a file or the prompt, creates the operator
 * and stops the application. The password never comes from the command line and is never logged.
 */
public class OperatorSetupCommand implements ApplicationRunner {

  private static final Logger LOG = LoggerFactory.getLogger(OperatorSetupCommand.class);

  /** The one line break, if any, that ends a password file. */
  private static final Pattern FINAL_LINE_BREAK = Pattern.compile("\\R\\z");

  private final OperatorSetup setup;
  private final OperatorSetupProperties properties;
  private final ConfigurableApplicationContext context;
  private final Console console;

  /**
   * Creates the command.
   *
   * @param setup creates the operator
   * @param properties who to create and where the password is
   * @param context the application, stopped once the operator exists
   * @param console the terminal to ask for the password, or {@code null} when there is none
   */
  public OperatorSetupCommand(
      OperatorSetup setup,
      OperatorSetupProperties properties,
      ConfigurableApplicationContext context,
      Console console) {
    this.setup = setup;
    this.properties = properties;
    this.context = context;
    this.console = console;
  }

  @Override
  public void run(ApplicationArguments args) {
    String password = password();
    var operator =
        setup.create(
            properties.email(), properties.name(), password, properties.force(), properties.role());
    LOG.info("Created platform operator {} ({})", operator.getId(), operator.getEmail());
    SpringApplication.exit(context, () -> 0);
  }

  /**
   * Reads the password from the file, or asks for it twice at the prompt.
   *
   * @return the password
   * @throws IllegalStateException when there is no file and no terminal, or the two typed passwords
   *     differ
   */
  String password() {
    if (properties.passwordFile() != null) {
      try {
        // Only the line break that ends the file is dropped; spaces are part of the password.
        return FINAL_LINE_BREAK
            .matcher(Files.readString(properties.passwordFile(), StandardCharsets.UTF_8))
            .replaceFirst("");
      } catch (IOException e) {
        throw new UncheckedIOException("Cannot read the operator password file", e);
      }
    }
    if (console == null) {
      throw new IllegalStateException(
          "No terminal to ask for the password; set dishpatch.operator-setup.password-file");
    }
    char[] first = console.readPassword("Password for %s: ", properties.email());
    char[] second = console.readPassword("Repeat the password: ");
    try {
      if (first == null || !Arrays.equals(first, second)) {
        throw new IllegalStateException("The passwords do not match");
      }
      return new String(first);
    } finally {
      clear(first);
      clear(second);
    }
  }

  private static void clear(char[] typed) {
    if (typed != null) {
      Arrays.fill(typed, ' ');
    }
  }
}
