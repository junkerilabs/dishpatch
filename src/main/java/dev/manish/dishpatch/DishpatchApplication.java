package dev.manish.dishpatch;

import dev.manish.dishpatch.shared.Branding;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.resilience.annotation.EnableResilientMethods;

/**
 * Entry point for the dishpatch service.
 *
 * <p>Spring Boot's in-memory user with a generated password is turned off: every caller signs in
 * with a token issued by the identity module, never with a default account.
 *
 * <p>Spring's {@code @Retryable} and {@code @ConcurrencyLimit} are switched on for outbound calls
 * (ADR 0014).
 *
 * <p>{@link Branding}, which several modules read, is registered here rather than by one of them.
 */
@EnableResilientMethods
@EnableConfigurationProperties(Branding.class)
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
public class DishpatchApplication {

  /**
   * Starts the application.
   *
   * @param args command-line arguments
   */
  public static void main(String[] args) {
    SpringApplication.run(DishpatchApplication.class, args);
  }
}
