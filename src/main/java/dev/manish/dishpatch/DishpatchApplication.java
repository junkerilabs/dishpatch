package dev.manish.dishpatch;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;

/**
 * Entry point for the dishpatch service.
 *
 * <p>Spring Boot's in-memory user with a generated password is turned off: every caller signs in
 * with a token issued by the identity module, never with a default account.
 */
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
