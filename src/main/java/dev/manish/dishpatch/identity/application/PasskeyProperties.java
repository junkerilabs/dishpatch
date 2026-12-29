package dev.manish.dishpatch.identity.application;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.Duration;
import java.util.List;
import org.hibernate.validator.constraints.time.DurationMax;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Passkey settings under {@code dishpatch.identity.passkeys} (KAN-190).
 *
 * @param origins the exact websites passkeys work on, such as {@code https://shop.example.com};
 *     empty switches passkeys off. Browsers allow passkeys only over HTTPS, and on localhost
 * @param appOrigins the Android apps that may sign in with those websites' passkeys (KAN-364), as
 *     Android names them: {@code android:apk-key-hash:} and the hash of the signing certificate. An
 *     iPhone app answers with the website's own origin, so it needs no entry
 * @param timeToLive how long the browser has to answer
 */
@Validated
@ConfigurationProperties("dishpatch.identity.passkeys")
public record PasskeyProperties(
    @DefaultValue
        List<
                @Pattern(
                    regexp = "https://[a-z0-9.-]+(:[0-9]{1,5})?|http://localhost(:[0-9]{1,5})?",
                    message = "must be an exact https origin such as https://shop.example.com")
                String>
            origins,
    @DefaultValue
        List<
                @Pattern(
                    regexp = "android:apk-key-hash:[A-Za-z0-9_-]{43}",
                    message = "must be android:apk-key-hash: and a SHA-256 in URL-safe Base64")
                String>
            appOrigins,
    @NotNull @DurationMin(minutes = 1) @DurationMax(minutes = 15) @DefaultValue("5m")
        Duration timeToLive) {

  /** Keeps the lists immutable once bound. */
  public PasskeyProperties {
    origins = List.copyOf(origins);
    appOrigins = List.copyOf(appOrigins);
  }
}
