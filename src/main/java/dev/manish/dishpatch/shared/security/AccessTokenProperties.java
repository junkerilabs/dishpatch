package dev.manish.dishpatch.shared.security;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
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
 * <p>Each audience has its own list of HMAC-SHA256 signing secrets, its own list of RSA private
 * keys, or both. The first private key signs new tokens (RS256), or the first secret (HS256) when
 * there is no private key; every key in both lists verifies. To rotate, put a new key first and
 * keep the old one second until the longest-lived token signed with it has expired ({@link
 * #timeToLive()}), then remove it. Moving from secrets to private keys works the same way: add the
 * private key, and empty the list of secrets after that time (KAN-183). Tokens name their key by
 * its RFC 7638 thumbprint, so keys need no separate id.
 *
 * <p>A secret is used as its UTF-8 bytes and must be at least 32 characters; generate one with
 * {@code openssl rand -base64 48}. A private key is the Base64 of its PKCS#8 DER form, at least
 * 2048 bits ({@code openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -outform DER |
 * openssl base64 -A}). No key may be shared by two audiences.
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
 * @param privateKeys RSA private keys per audience; none by default, so the secrets sign
 */
@Validated
@ConfigurationProperties("dishpatch.security.access-tokens")
public record AccessTokenProperties(
    @NotBlank String issuer,
    @NotNull @DurationMin(minutes = 1) @DurationMax(hours = 1) @DefaultValue("15m")
        Duration timeToLive,
    List<@NotBlank @Size(min = 32) String> customerKeys,
    List<@NotBlank @Size(min = 32) String> staffKeys,
    List<@NotBlank @Size(min = 32) String> operatorKeys,
    @NotNull @DurationMin(minutes = 1) @DurationMax(minutes = 15) @DefaultValue("5m")
        Duration operatorTimeToLive,
    @NotNull @DurationMin(seconds = 30) @DurationMax(minutes = 5) @DefaultValue("2m")
        Duration operatorPasswordStepTimeToLive,
    @Valid @DefaultValue PrivateKeys privateKeys) {

  /** Keeps the lists immutable, and refuses an audience with no key and a key two share. */
  public AccessTokenProperties {
    customerKeys = copy(customerKeys);
    staffKeys = copy(staffKeys);
    operatorKeys = copy(operatorKeys);
    Objects.requireNonNull(privateKeys, "privateKeys");
    Set<String> seen = new HashSet<>();
    for (TokenAudience audience : TokenAudience.values()) {
      if (audience.keyHolder() != audience) {
        continue; // signs with another audience's keys, on purpose
      }
      Set<String> keys = new HashSet<>(secrets(audience, customerKeys, staffKeys, operatorKeys));
      keys.addAll(privateKeys.of(audience));
      if (keys.isEmpty()) {
        throw new IllegalArgumentException(
            "dishpatch.security.access-tokens: the %s audience has no signing key"
                .formatted(audience.claimValue()));
      }
      for (String key : keys) {
        if (!seen.add(key)) {
          throw new IllegalArgumentException(
              "dishpatch.security.access-tokens: each audience needs its own signing keys;"
                  + " the same key is configured for two audiences");
        }
      }
    }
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
    return secrets(audience, customerKeys, staffKeys, operatorKeys);
  }

  private static List<String> secrets(
      TokenAudience audience, List<String> customer, List<String> staff, List<String> operator) {
    return switch (audience) {
      case CUSTOMER -> customer;
      case STAFF, DEVICE -> staff;
      case OPERATOR, OPERATOR_ACCESS -> operator;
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

  /**
   * Each audience's RSA private keys, newest first, in Base64 of their PKCS#8 DER form (KAN-183).
   *
   * @param customer the keys for customer tokens
   * @param staff the keys for staff tokens
   * @param operator the keys for platform operator tokens
   */
  public record PrivateKeys(
      List<@NotBlank String> customer,
      List<@NotBlank String> staff,
      List<@NotBlank String> operator) {

    /** No private keys: every audience signs with its secrets. */
    public static final PrivateKeys NONE = new PrivateKeys(null, null, null);

    /** Keeps the lists immutable. */
    public PrivateKeys {
      customer = copy(customer);
      staff = copy(staff);
      operator = copy(operator);
    }

    /**
     * The private keys of one audience, newest first.
     *
     * @param audience the audience
     * @return its keys, empty when its secrets sign
     */
    public List<String> of(TokenAudience audience) {
      return secrets(audience, customer, staff, operator);
    }

    /** Leaves the keys out, so they never reach a log or an error report. */
    @Override
    public String toString() {
      return "PrivateKeys[customer=%d, staff=%d, operator=%d]"
          .formatted(customer.size(), staff.size(), operator.size());
    }
  }
}
