package dev.manish.dishpatch.shared.seed;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * The demo seed's settings. The password is never in the code: it comes from {@code
 * DISHPATCH_SEED_PASSWORD} and must meet the password rules.
 *
 * @param password the password every demo account signs in with
 */
@Validated
@ConfigurationProperties("dishpatch.seed")
public record DemoSeedProperties(@NotBlank String password) {

  /** Keeps the password out of logs and error messages. */
  @Override
  public String toString() {
    return "DemoSeedProperties[password=******]";
  }
}
