package dev.manish.dishpatch.shared.security;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.hibernate.validator.constraints.time.DurationMax;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * How access tokens are signed and how long they last.
 *
 * <p>Each audience has its own list of HMAC-SHA256 signing secrets. The first secret signs new
 * tokens; every secret in the list verifies. To rotate, put a new secret first and keep the old one
 * second until the longest-lived token signed with it has expired ({@link #timeToLive()}), then
 * remove it. Tokens name their key by its RFC 7638 thumbprint, so secrets need no separate id.
 *
 * <p>A secret is used as its UTF-8 bytes and must be at least 32 characters; generate one with
 * {@code openssl rand -base64 48}. No secret may be shared by two audiences.
 *
 * @param issuer the issuer the tokens name, normally the API's public URL; each audience adds its
 *     own suffix ({@link TokenAudience#issuer(String)})
 * @param timeToLive how long a tenant user's access token is valid, 15 minutes by default
 * @param customerKeys signing secrets for customer tokens, newest first
 * @param staffKeys signing secrets for staff tokens, newest first
 * @param operatorKeys signing secrets for platform operator tokens, newest first
 * @param operatorTimeToLive how long a platform operator's access token is valid, 5 minutes by
 *     default: operators can do the most, so a stolen token is useful for the least time
 * @param operatorPasswordStepTimeToLive how long the token between an operator's password and
 *     second step is valid, 2 minutes by default (KAN-245): it proves only the password, so it
 *     lives just long enough to enter a code
 */
@Validated
@ConfigurationProperties("dishpatch.security.access-tokens")
public record AccessTokenProperties(
    @NotBlank String issuer,
    @NotNull @DurationMin(minutes = 1) @DurationMax(hours = 1) @DefaultValue("15m")
        Duration timeToLive,
    @NotEmpty List<@NotBlank @Size(min = 32) String> customerKeys,
    @NotEmpty List<@NotBlank @Size(min = 32) String> staffKeys,
    @NotEmpty List<@NotBlank @Size(min = 32) String> operatorKeys,
    @NotNull @DurationMin(minutes = 1) @DurationMax(minutes = 15) @DefaultValue("5m")
        Duration operatorTimeToLive,
    @NotNull @DurationMin(seconds = 30) @DurationMax(minutes = 5) @DefaultValue("2m")
        Duration operatorPasswordStepTimeToLive) {

  /** Keeps the lists immutable and refuses a secret that two audiences share. */
  public AccessTokenProperties {
    customerKeys = copy(customerKeys);
    staffKeys = copy(staffKeys);
    operatorKeys = copy(operatorKeys);
    Set<String> seen = new HashSet<>();
    for (List<String> keys : List.of(customerKeys, staffKeys, operatorKeys)) {
      for (String key : Set.copyOf(keys)) {
        if (!seen.add(key)) {
          throw new IllegalArgumentException(
              "dishpatch.security.access-tokens: each audience needs its own signing keys;"
                  + " the same key is configured for two audiences");
        }
      }
    }
  }

  /**
   * Properties with the default password-step lifetime, for callers that do not set it.
   *
   * @param issuer the issuer the tokens name
   * @param timeToLive how long a tenant user's access token is valid
   * @param customerKeys signing secrets for customer tokens, newest first
   * @param staffKeys signing secrets for staff tokens, newest first
   * @param operatorKeys signing secrets for platform operator tokens, newest first
   * @param operatorTimeToLive how long a platform operator's access token is valid
   */
  public AccessTokenProperties(
      String issuer,
      Duration timeToLive,
      List<String> customerKeys,
      List<String> staffKeys,
      List<String> operatorKeys,
      Duration operatorTimeToLive) {
    this(
        issuer,
        timeToLive,
        customerKeys,
        staffKeys,
        operatorKeys,
        operatorTimeToLive,
        Duration.ofMinutes(2));
  }

  /**
   * How long an access token for an audience is valid.
   *
   * @param audience the audience
   * @return the lifetime
   */
  public Duration timeToLive(TokenAudience audience) {
    return audience == TokenAudience.OPERATOR ? operatorTimeToLive : timeToLive;
  }

  /**
   * The signing secrets of one audience, newest first.
   *
   * @param audience the audience
   * @return its secrets
   */
  public List<String> keys(TokenAudience audience) {
    return switch (audience) {
      case CUSTOMER -> customerKeys;
      case STAFF -> staffKeys;
      case OPERATOR -> operatorKeys;
    };
  }

  /** Leaves the secrets out, so they never reach a log or an error report. */
  @Override
  public String toString() {
    return "AccessTokenProperties[issuer=%s, timeToLive=%s, operatorTimeToLive=%s]"
        .formatted(issuer, timeToLive, operatorTimeToLive);
  }

  /**
   * An immutable copy of a key list, empty when the setting is missing.
   *
   * @param keys the bound list, possibly {@code null}
   * @return the copy
   */
  private static List<String> copy(List<String> keys) {
    return List.copyOf(Objects.requireNonNullElse(keys, List.of()));
  }
}
