package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.infrastructure.PasskeyCeremonyRepository;
import dev.manish.dishpatch.identity.infrastructure.UserPasskeyRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.Branding;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

/** Wires passkeys (KAN-190). */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PasskeyProperties.class)
class PasskeyConfiguration {

  /**
   * The passkey use cases.
   *
   * @param users the user table
   * @param passkeys the passkey table
   * @param ceremonies the attempts in progress
   * @param properties the websites passkeys work on
   * @param passwordEncoder checks the password before a passkey is added
   * @param authenticators checks the second step before a passkey is added
   * @param events publishes audit events
   * @param transactions runs each step
   * @param branding the name a device shows beside the passkey
   * @return the use cases
   */
  @Bean
  Passkeys passkeys(
      UserRepository users,
      UserPasskeyRepository passkeys,
      PasskeyCeremonyRepository ceremonies,
      PasskeyProperties properties,
      PasswordEncoder passwordEncoder,
      StaffAuthenticators authenticators,
      ApplicationEventPublisher events,
      TransactionTemplate transactions,
      Branding branding) {
    return new Passkeys(
        users,
        passkeys,
        ceremonies,
        properties,
        passwordEncoder,
        authenticators,
        events,
        transactions,
        branding.name(),
        Clock.systemUTC());
  }
}
