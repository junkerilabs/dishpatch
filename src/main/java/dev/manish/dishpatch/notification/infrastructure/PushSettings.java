package dev.manish.dishpatch.notification.infrastructure;

import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * How messages reach phones.
 *
 * @param provider the service that carries them; with none, phones register and nothing is sent
 * @param accessToken what the service asks for when the account wants signed calls; may be empty
 */
@Validated
@ConfigurationProperties("dishpatch.push")
record PushSettings(
    @DefaultValue("none") @NotNull Provider provider,
    @DefaultValue("") @NotNull String accessToken) {

  /** The services there are. */
  enum Provider {
    /** Nothing is sent. */
    NONE,
    /** Expo's push service. */
    EXPO
  }

  /** Leaves out the access token. */
  @Override
  public String toString() {
    return "PushSettings[provider=%s]".formatted(provider);
  }
}
