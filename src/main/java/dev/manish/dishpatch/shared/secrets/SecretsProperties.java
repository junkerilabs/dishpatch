package dev.manish.dishpatch.shared.secrets;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * The key set that encrypts stored secrets.
 *
 * @param keyset a Tink AES-256-GCM key set in Tink's JSON format, from the environment's secret
 *     store; never committed. How to make and rotate one is in {@code
 *     docs/operations/secret-encryption.md}.
 */
@Validated
@ConfigurationProperties("dishpatch.secrets")
public record SecretsProperties(@NotBlank String keyset) {

  /** Leaves the key set out, so it never reaches a log or an error report. */
  @Override
  public String toString() {
    return "SecretsProperties[keyset=<hidden>]";
  }
}
