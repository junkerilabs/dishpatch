package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.infrastructure.OperatorLockouts;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * The break-glass command (KAN-243), only with the {@code reset-operator-authenticator} profile.
 * Run it on the host when an operator lost both their authenticator and their recovery codes and no
 * other operator can reset it (docs/operations/runbooks.md):
 *
 * <pre>
 * SPRING_PROFILES_ACTIVE=prod,reset-operator-authenticator \
 * DISHPATCH_OPERATOR_RESET_EMAIL=ops@example.com \
 * java -jar dishpatch.jar
 * </pre>
 */
@Configuration(proxyBeanMethods = false)
@Profile(OperatorAuthenticatorResetConfiguration.PROFILE)
@EnableConfigurationProperties(OperatorAuthenticatorResetProperties.class)
public class OperatorAuthenticatorResetConfiguration {

  /** The profile that runs the command. */
  public static final String PROFILE = "reset-operator-authenticator";

  /**
   * Resets authenticators for the command.
   *
   * @param operators the operator table
   * @param authenticators removes the authenticator and recovery codes
   * @param sessions ends the operator's sessions
   * @param lockouts clears the operator's lockout
   * @param events where the audit event is published
   * @return the use case
   */
  @Bean
  OperatorAuthenticatorReset operatorAuthenticatorReset(
      OperatorRepository operators,
      OperatorAuthenticators authenticators,
      OperatorRefreshTokens sessions,
      OperatorLockouts lockouts,
      ApplicationEventPublisher events) {
    return new OperatorAuthenticatorReset(operators, authenticators, sessions, lockouts, events);
  }

  /**
   * The command itself.
   *
   * @param reset resets the authenticator
   * @param properties whose authenticator
   * @param context the application, stopped afterwards
   * @return the runner
   */
  @Bean
  OperatorAuthenticatorResetCommand operatorAuthenticatorResetCommand(
      OperatorAuthenticatorReset reset,
      OperatorAuthenticatorResetProperties properties,
      ConfigurableApplicationContext context) {
    return new OperatorAuthenticatorResetCommand(reset, properties, context);
  }
}
