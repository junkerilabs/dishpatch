package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.application.OperatorAuthenticatorReset.Result;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * The break-glass command (KAN-243), run with the {@code reset-operator-authenticator} profile. It
 * resets one operator's authenticator, ends their sessions, clears their lockout, says what it did
 * and stops the application. An unknown email stops it with an error and changes nothing.
 */
public class OperatorAuthenticatorResetCommand implements ApplicationRunner {

  private static final Logger LOG =
      LoggerFactory.getLogger(OperatorAuthenticatorResetCommand.class);

  private final OperatorAuthenticatorReset reset;
  private final OperatorAuthenticatorResetProperties properties;
  private final ConfigurableApplicationContext context;

  /**
   * Creates the command.
   *
   * @param reset resets the authenticator
   * @param properties whose authenticator
   * @param context the application, stopped once the reset is done
   */
  public OperatorAuthenticatorResetCommand(
      OperatorAuthenticatorReset reset,
      OperatorAuthenticatorResetProperties properties,
      ConfigurableApplicationContext context) {
    this.reset = reset;
    this.properties = properties;
    this.context = context;
  }

  @Override
  public void run(ApplicationArguments args) {
    Result result = reset.reset(properties.email());
    LOG.info(
        """
        Reset the authenticator of platform operator {} ({}): authenticator removed: {}, \
        lockout cleared: {}, every session ended. They must sign in now and set up a new \
        authenticator app.\
        """,
        result.operator().getId(),
        result.operator().getEmail(),
        result.hadAuthenticator(),
        result.wasLocked());
    SpringApplication.exit(context, () -> 0);
  }
}
