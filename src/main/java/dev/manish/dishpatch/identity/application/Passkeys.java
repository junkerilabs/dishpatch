package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.PasskeyCeremony;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserPasskey;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.PasskeyCeremonyRepository;
import dev.manish.dishpatch.identity.infrastructure.UserPasskeyRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.SecurityErrorCode;
import java.net.URI;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.webauthn.api.AuthenticatorAssertionResponse;
import org.springframework.security.web.webauthn.api.AuthenticatorAttestationResponse;
import org.springframework.security.web.webauthn.api.AuthenticatorSelectionCriteria;
import org.springframework.security.web.webauthn.api.Bytes;
import org.springframework.security.web.webauthn.api.CredentialRecord;
import org.springframework.security.web.webauthn.api.PublicKeyCredential;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialCreationOptions;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialRequestOptions;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialRpEntity;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialUserEntity;
import org.springframework.security.web.webauthn.api.ResidentKeyRequirement;
import org.springframework.security.web.webauthn.api.UserVerificationRequirement;
import org.springframework.security.web.webauthn.jackson.WebauthnJacksonModule;
import org.springframework.security.web.webauthn.management.ImmutablePublicKeyCredentialCreationOptionsRequest;
import org.springframework.security.web.webauthn.management.ImmutablePublicKeyCredentialRequestOptionsRequest;
import org.springframework.security.web.webauthn.management.ImmutableRelyingPartyRegistrationRequest;
import org.springframework.security.web.webauthn.management.RelyingPartyAuthenticationRequest;
import org.springframework.security.web.webauthn.management.RelyingPartyPublicKey;
import org.springframework.security.web.webauthn.management.Webauthn4JRelyingPartyOperations;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Passkeys (KAN-190): people add them to their account and sign in with them instead of a password.
 * Spring Security creates and checks every WebAuthn message ({@link
 * Webauthn4JRelyingPartyOperations}); this class keeps the challenge between the two calls, since
 * the API has no web session, and decides who may do what.
 *
 * <p>Each website has its own passkeys, because a browser offers one only on the site it was made
 * on. The site is the request's origin, which has to be one of {@link PasskeyProperties#origins};
 * with none set, passkeys are off. A device must check the person (fingerprint, face or PIN) every
 * time, so a passkey counts as both sign-in steps and no authenticator code is asked for.
 *
 * <p>The password stays: someone without their passkeys signs in with it, or resets it by email.
 */
public class Passkeys {

  /** The most passkeys one person keeps. */
  static final int MAX_PER_PERSON = 10;

  private static final Logger LOG = LoggerFactory.getLogger(Passkeys.class);

  private static final TypeReference<Map<String, Object>> JSON_OBJECT = new TypeReference<>() {};
  private static final TypeReference<PublicKeyCredential<AuthenticatorAttestationResponse>>
      NEW_CREDENTIAL = new TypeReference<>() {};
  private static final TypeReference<PublicKeyCredential<AuthenticatorAssertionResponse>>
      USED_CREDENTIAL = new TypeReference<>() {};

  private final UserRepository users;
  private final UserPasskeyRepository passkeys;
  private final PasskeyCeremonyRepository ceremonies;
  private final PasskeyStore store;
  private final PasskeyProperties properties;
  private final PasswordEncoder passwordEncoder;
  private final StaffAuthenticators authenticators;
  private final ApplicationEventPublisher events;
  private final TransactionOperations transactions;
  private final String appName;
  private final Clock clock;
  private final JsonMapper json =
      JsonMapper.builder().addModule(new WebauthnJacksonModule()).build();

  /**
   * Creates the use cases.
   *
   * @param users the user table
   * @param passkeys the passkey table
   * @param ceremonies the attempts in progress
   * @param properties the websites passkeys work on
   * @param passwordEncoder checks the password before a passkey is added
   * @param authenticators checks the second step before a passkey is added
   * @param events publishes audit events
   * @param transactions runs each step
   * @param appName the name a device shows beside the passkey
   * @param clock the time of each step
   */
  @SuppressWarnings("java:S107") // Each collaborator is a separate concern of the ceremonies.
  Passkeys(
      UserRepository users,
      UserPasskeyRepository passkeys,
      PasskeyCeremonyRepository ceremonies,
      PasskeyProperties properties,
      PasswordEncoder passwordEncoder,
      StaffAuthenticators authenticators,
      ApplicationEventPublisher events,
      TransactionOperations transactions,
      String appName,
      Clock clock) {
    this.users = users;
    this.passkeys = passkeys;
    this.ceremonies = ceremonies;
    this.store = new PasskeyStore(users, passkeys, clock);
    this.properties = properties;
    this.passwordEncoder = passwordEncoder;
    this.authenticators = authenticators;
    this.events = events;
    this.transactions = transactions;
    this.appName = appName;
    this.clock = clock;
  }

  /**
   * The person's passkeys, oldest first.
   *
   * @param userId the signed-in person
   * @return the passkeys
   */
  public List<UserPasskey> list(UUID userId) {
    return passkeys.findByUserId(userId);
  }

  /**
   * Starts adding a passkey. It asks for the password, and for a code when the person has an
   * authenticator app, because a passkey later signs in without either: a stolen session, or one
   * with the password, can't leave a passkey behind. It also needs a confirmed email, so nobody
   * plants one on an account made with someone else's address.
   *
   * @param userId the signed-in person
   * @param currentPassword the password they sign in with
   * @param code six digits or a recovery code when they have an app, or null
   * @param origin the website the browser is on
   * @return what the browser's {@code navigator.credentials.create} needs
   * @throws DomainException with {@link IdentityErrorCode#PASSKEYS_NOT_AVAILABLE}, {@link
   *     IdentityErrorCode#CURRENT_PASSWORD_INCORRECT}, {@link
   *     SecurityErrorCode#EMAIL_NOT_VERIFIED}, {@link IdentityErrorCode#PASSKEY_LIMIT_REACHED},
   *     {@link IdentityErrorCode#SECOND_FACTOR_REQUIRED} or {@link
   *     IdentityErrorCode#INVALID_SECOND_FACTOR_CODE}
   */
  public Ceremony startAdding(UUID userId, String currentPassword, String code, String origin) {
    requireOrigin(origin);
    User user = activeUser(userId);
    if (!passwordEncoder.matches(currentPassword, user.getPasswordHash())) {
      throw new DomainException(
          IdentityErrorCode.CURRENT_PASSWORD_INCORRECT, "The current password is incorrect.");
    }
    if (user.getEmailVerifiedAt().isEmpty()) {
      throw new DomainException(
          SecurityErrorCode.EMAIL_NOT_VERIFIED, "Confirm your email address first.");
    }
    requireRoom(userId);
    authenticators.requireCode(userId, code);
    return transactions.execute(status -> {
      Bytes challenge = Bytes.random();
      return open(userId, challenge, origin, creationOptions(user, origin, challenge));
    });
  }

  /**
   * Adds the passkey the browser created.
   *
   * @param userId the signed-in person
   * @param ceremonyId the attempt {@link #startAdding} opened
   * @param label the name the person gives it
   * @param credential the browser's answer, as {@code PublicKeyCredential.toJSON()} writes it
   * @return the passkey
   * @throws DomainException with {@link IdentityErrorCode#PASSKEY_REFUSED} when the attempt ran
   *     out, was answered already or the answer does not match it
   */
  public UserPasskey add(
      UUID userId, UUID ceremonyId, String label, Map<String, Object> credential) {
    PasskeyCeremony ceremony = close(ceremonyId, Optional.of(userId));
    return transactions.execute(status -> {
      users.lockById(userId);
      User user = activeUser(userId);
      requireRoom(userId);
      Bytes challenge = new Bytes(ceremony.getChallenge());
      CredentialRecord added =
          checked(() ->
              relyingParty(ceremony.getOrigin(), challenge)
                  .registerCredential(
                      new ImmutableRelyingPartyRegistrationRequest(
                          creationOptions(user, ceremony.getOrigin(), challenge),
                          new RelyingPartyPublicKey(
                              json.convertValue(credential, NEW_CREDENTIAL), label.strip()))));
      events.publishEvent(AuditEvent.onUser("PASSKEY_ADDED", userId));
      return passkeys.findLockedByCredentialId(added.getCredentialId().getBytes()).orElseThrow();
    });
  }

  /**
   * Removes one of the person's passkeys; it stops working at once.
   *
   * @param userId the signed-in person
   * @param passkeyId the passkey
   * @throws DomainException with {@code NOT_FOUND} when it is not theirs
   */
  public void remove(UUID userId, UUID passkeyId) {
    transactions.executeWithoutResult(status -> {
      passkeys.delete(
          passkeys
              .findByIdAndUserId(passkeyId, userId)
              .orElseThrow(
                  () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such passkey.")));
      events.publishEvent(AuditEvent.onUser("PASSKEY_REMOVED", userId));
    });
  }

  /**
   * Starts a sign-in. Nobody says who they are: the device offers the passkeys it holds for the
   * site, so the answer reveals nothing about any account.
   *
   * @param origin the website the browser is on
   * @return what the browser's {@code navigator.credentials.get} needs
   * @throws DomainException with {@link IdentityErrorCode#PASSKEYS_NOT_AVAILABLE}
   */
  public Ceremony startSignIn(String origin) {
    requireOrigin(origin);
    return transactions.execute(status -> {
      Bytes challenge = Bytes.random();
      return open(null, challenge, origin, requestOptions(origin, challenge));
    });
  }

  /**
   * Checks the browser's answer to a sign-in.
   *
   * @param ceremonyId the attempt {@link #startSignIn} opened
   * @param credential the browser's answer, as {@code PublicKeyCredential.toJSON()} writes it
   * @param kind where the person signs in; only an app may answer as one of our Android apps
   * @return the person who signed in
   * @throws DomainException with {@link IdentityErrorCode#PASSKEY_REFUSED}
   */
  UUID verifySignIn(UUID ceremonyId, Map<String, Object> credential, SessionKind kind) {
    PasskeyCeremony ceremony = close(ceremonyId, Optional.empty());
    return transactions.execute(status -> {
      Bytes challenge = new Bytes(ceremony.getChallenge());
      PublicKeyCredentialUserEntity person =
          checked(() ->
              relyingParty(ceremony.getOrigin(), challenge, answeringOrigins(ceremony, kind))
                  .authenticate(
                      new RelyingPartyAuthenticationRequest(
                          requestOptions(ceremony.getOrigin(), challenge),
                          json.convertValue(credential, USED_CREDENTIAL))));
      return PasskeyStore.userId(person.getId()).orElseThrow(Passkeys::refused);
    });
  }

  private Ceremony open(UUID userId, Bytes challenge, String origin, Object options) {
    PasskeyCeremony ceremony =
        ceremonies.save(
            new PasskeyCeremony(
                userId,
                challenge.getBytes(),
                origin,
                clock.instant().plus(properties.timeToLive())));
    return new Ceremony(ceremony.getId(), json.convertValue(options, JSON_OBJECT));
  }

  /** Takes the attempt in a transaction of its own, so a wrong answer uses it up too. */
  private PasskeyCeremony close(UUID ceremonyId, Optional<UUID> userId) {
    Optional<PasskeyCeremony> open =
        transactions.execute(status -> {
          Optional<PasskeyCeremony> ceremony = ceremonies.findLockedById(ceremonyId);
          ceremony.ifPresent(ceremonies::delete);
          return ceremony;
        });
    return open.filter(ceremony -> ceremony.isOpen(clock.instant()))
        .filter(ceremony -> ceremony.getUserId().equals(userId))
        .orElseThrow(Passkeys::refused);
  }

  private PublicKeyCredentialCreationOptions creationOptions(
      User user, String origin, Bytes challenge) {
    Authentication person =
        UsernamePasswordAuthenticationToken.authenticated(user.getEmail(), null, List.of());
    return relyingParty(origin, challenge)
        .createPublicKeyCredentialCreationOptions(
            new ImmutablePublicKeyCredentialCreationOptionsRequest(person));
  }

  private PublicKeyCredentialRequestOptions requestOptions(String origin, Bytes challenge) {
    return relyingParty(origin, challenge)
        .createCredentialRequestOptions(
            new ImmutablePublicKeyCredentialRequestOptionsRequest(null));
  }

  /**
   * Spring Security's passkey support for one website and one challenge. The same options come out
   * when the attempt starts and when it is answered, so only the challenge has to be stored.
   */
  private Webauthn4JRelyingPartyOperations relyingParty(String origin, Bytes challenge) {
    return relyingParty(origin, challenge, Set.of(origin));
  }

  private Webauthn4JRelyingPartyOperations relyingParty(
      String origin, Bytes challenge, Set<String> answeringOrigins) {
    String site = URI.create(origin).getHost();
    Webauthn4JRelyingPartyOperations operations =
        new Webauthn4JRelyingPartyOperations(
            store.people(),
            store.credentials(site),
            PublicKeyCredentialRpEntity.builder().id(site).name(appName).build(),
            answeringOrigins);
    operations.setCustomizeCreationOptions(options ->
        options
            .challenge(challenge)
            .timeout(properties.timeToLive())
            .authenticatorSelection(
                AuthenticatorSelectionCriteria.builder()
                    .residentKey(ResidentKeyRequirement.REQUIRED)
                    .userVerification(UserVerificationRequirement.REQUIRED)
                    .build()));
    operations.setCustomizeRequestOptions(options ->
        options
            .challenge(challenge)
            .timeout(properties.timeToLive())
            .userVerification(UserVerificationRequirement.REQUIRED));
    return operations;
  }

  /**
   * The website the attempt is for and, for an app, our Android apps, which answer as themselves.
   */
  private Set<String> answeringOrigins(PasskeyCeremony ceremony, SessionKind kind) {
    Set<String> origins = new HashSet<>(Set.of(ceremony.getOrigin()));
    if (kind == SessionKind.APP) {
      origins.addAll(properties.appOrigins());
    }
    return Set.copyOf(origins);
  }

  /**
   * Runs one of Spring Security's checks. It and WebAuthn4J report a bad answer with many kinds of
   * unchecked exception and no common type, so, like Spring Security's own provider, everything but
   * our own refusals and database trouble counts as a refused passkey.
   */
  private static <T> T checked(Supplier<T> check) {
    try {
      return check.get();
    } catch (DomainException | DataAccessException e) {
      throw e;
    } catch (RuntimeException e) {
      LOG.info("Refused a passkey: {}", e.toString());
      throw refused();
    }
  }

  private void requireOrigin(String origin) {
    if (origin == null || !properties.origins().contains(origin)) {
      throw new DomainException(
          IdentityErrorCode.PASSKEYS_NOT_AVAILABLE, "This website does not offer passkeys.");
    }
  }

  private void requireRoom(UUID userId) {
    if (passkeys.findByUserId(userId).size() >= MAX_PER_PERSON) {
      throw new DomainException(
          IdentityErrorCode.PASSKEY_LIMIT_REACHED,
          "You have %d passkeys already. Remove one first.".formatted(MAX_PER_PERSON));
    }
  }

  private User activeUser(UUID userId) {
    return users
        .findByIdAndStatus(userId, UserStatus.ACTIVE)
        .orElseThrow(() ->
            new DomainException(
                IdentityErrorCode.INVALID_CREDENTIALS, "Sign in again to continue."));
  }

  private static DomainException refused() {
    return new DomainException(
        IdentityErrorCode.PASSKEY_REFUSED, "The passkey was not accepted. Try again.");
  }

  /**
   * A started attempt.
   *
   * @param id names the attempt when the browser's answer is sent
   * @param publicKey the options for the browser, as its {@code PublicKeyCredential
   *     .parseCreationOptionsFromJSON} or {@code parseRequestOptionsFromJSON} reads them
   */
  public record Ceremony(UUID id, Map<String, Object> publicKey) {}
}
