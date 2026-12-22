package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * The first-operator command (KAN-164), only with the {@code create-operator} profile. Run it once
 * in a new environment:
 *
 * <pre>
 * SPRING_PROFILES_ACTIVE=prod,create-operator \
 * DISHPATCH_OPERATOR_SETUP_EMAIL=ops@example.com DISHPATCH_OPERATOR_SETUP_NAME="Ops" \
 * java -jar dishpatch.jar
 * </pre>
 */
@Configuration(proxyBeanMethods = false)
@Profile(OperatorSetupConfiguration.PROFILE)
@EnableConfigurationProperties(OperatorSetupProperties.class)
public class OperatorSetupConfiguration {

  /** The profile that runs the command. */
  public static final String PROFILE = "create-operator";

  /**
   * Creates operators for the command.
   *
   * @param operators the operator table
   * @param passwordPolicy the password rules
   * @param passwordEncoder hashes the password
   * @param events where the audit event is published
   * @return the use case
   */
  @Bean
  OperatorSetup operatorSetup(
      OperatorRepository operators,
      PasswordPolicy passwordPolicy,
      PasswordEncoder passwordEncoder,
      ApplicationEventPublisher events) {
    return new OperatorSetup(operators, passwordPolicy, passwordEncoder, events);
  }

  /**
   * The command itself.
   *
   * @param setup creates the operator
   * @param properties who to create
   * @param context the application, stopped afterwards
   * @return the runner
   */
  @Bean
  OperatorSetupCommand operatorSetupCommand(
      OperatorSetup setup,
      OperatorSetupProperties properties,
      ConfigurableApplicationContext context) {
    return new OperatorSetupCommand(setup, properties, context, System.console());
  }
}
