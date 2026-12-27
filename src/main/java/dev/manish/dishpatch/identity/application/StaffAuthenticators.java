package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.StaffSignInSettings;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserAuthenticator;
import dev.manish.dishpatch.identity.domain.UserRecoveryCode;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.StaffSignInSettingsRepository;
import dev.manish.dishpatch.identity.infrastructure.UserAuthenticatorRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRecoveryCodeRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AuditEvent;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

/**
 * The second sign-in step for a restaurant's owners and staff (KAN-182): an authenticator app, with
 * recovery codes for a lost phone. It uses the operators' secrets, codes and recovery codes ({@link
 * AuthenticatorSecrets}, {@link RecoveryCodes}).
 *
 * <p>Each person chooses whether to use it, unless their restaurant requires it. Someone who has to
 * set it up and has not still signs in, but their access token carries no roles, so it opens only
 * their own account pages, where they set it up ({@link #setupRequired}).
 */
public class StaffAuthenticators {

  private static final Pattern APP_CODE = Pattern.compile("\\d{6}");

  private final UserRepository users;
  private final UserAuthenticatorRepository authenticators;
  private final UserRecoveryCodeRepository recoveryCodes;
  private final StaffSignInSettingsRepository settings;
  private final RefreshTokens refreshTokens;
  private final AuthenticatorSecrets secrets;
  private final RecoveryCodes codes;
  private final PasswordEncoder passwordEncoder;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param users the user table
   * @param authenticators the authenticator table
   * @param recoveryCodes the recovery code table
   * @param settings each restaurant's rules
   * @param refreshTokens ends sessions after a reset
   * @param secrets creates and checks the encrypted secrets
   * @param passwordEncoder checks passwords and hashes recovery codes
   * @param events publishes audit events
   * @param clock the time of each step
   */
  @SuppressWarnings("java:S107") // Each collaborator is a separate concern of the second step.
  StaffAuthenticators(
      UserRepository users,
      UserAuthenticatorRepository authenticators,
      UserRecoveryCodeRepository recoveryCodes,
      StaffSignInSettingsRepository settings,
      RefreshTokens refreshTokens,
      AuthenticatorSecrets secrets,
      PasswordEncoder passwordEncoder,
      ApplicationEventPublisher events,
      Clock clock) {
    this.users = users;
    this.authenticators = authenticators;
    this.recoveryCodes = recoveryCodes;
    this.settings = settings;
    this.refreshTokens = refreshTokens;
    this.secrets = secrets;
    this.codes = new RecoveryCodes(passwordEncoder);
    this.passwordEncoder = passwordEncoder;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Checks the second step of a sign-in whose password was right.
   *
   * @param userId the person signing in
   * @param code the authenticator app's code or a recovery code, or {@code null} for none
   * @return whether the sign-in may go on
   */
  @Transactional
  public SignInCheck check(UUID userId, String code) {
    if (!authenticators.existsByUserIdAndConfirmedAtIsNotNull(userId)) {
      return SignInCheck.PASSED;
    }
    if (code == null || code.isBlank()) {
      return SignInCheck.CODE_MISSING;
    }
    return accepts(userId, code.strip()) ? SignInCheck.PASSED : SignInCheck.CODE_WRONG;
  }

  /**
   * Asks for the second step before something that would let a person skip it later, such as adding
   * a passkey.
   *
   * @param userId the person, whose password was correct
   * @param code six digits or a recovery code, or null when none was given
   * @throws DomainException with {@link IdentityErrorCode#SECOND_FACTOR_REQUIRED} or {@link
   *     IdentityErrorCode#INVALID_SECOND_FACTOR_CODE}
   */
  @Transactional
  public void requireCode(UUID userId, String code) {
    SignInCheck check = check(userId, code);
    if (check == SignInCheck.CODE_MISSING) {
      throw new DomainException(
          IdentityErrorCode.SECOND_FACTOR_REQUIRED,
          "Enter the code from your authenticator app, or a recovery code.");
    }
    if (check == SignInCheck.CODE_WRONG) {
      throw wrongCode();
    }
  }

  /**
   * Whether the person must set up an authenticator before they can work.
   *
   * @param user the person
   * @return true for staff without one, when their restaurant requires it
   */
  @Transactional(readOnly = true)
  public boolean setupRequired(SignInUser user) {
    return user.isStaff()
        && isRequired()
        && !authenticators.existsByUserIdAndConfirmedAtIsNotNull(user.getId());
  }

  /**
   * Where a person stands with their second step.
   *
   * @param userId the signed-in person
   * @return whether it is on and required, and the recovery codes left
   */
  @Transactional(readOnly = true)
  public Status status(UUID userId) {
    return new Status(
        authenticators.existsByUserIdAndConfirmedAtIsNotNull(userId),
        isRequired(),
        recoveryCodes.countByUserId(userId));
  }

  /**
   * Starts setting up an authenticator app, or starts over with a new secret. Nothing changes at
   * sign-in until a code confirms it. It asks for the password, so a stolen session can't put its
   * own phone on the account and lock the owner out.
   *
   * @param userId the signed-in person
   * @param currentPassword the password they sign in with
   * @return what they add to their app
   * @throws DomainException with {@link IdentityErrorCode#CURRENT_PASSWORD_INCORRECT} or {@link
   *     IdentityErrorCode#SECOND_FACTOR_ALREADY_SET_UP}
   */
  @Transactional
  public AuthenticatorEnrolment start(UUID userId, String currentPassword) {
    User user = activeUser(userId);
    if (!passwordEncoder.matches(currentPassword, user.getPasswordHash())) {
      throw new DomainException(
          IdentityErrorCode.CURRENT_PASSWORD_INCORRECT, "The current password is incorrect.");
    }
    // Under the person's row lock, so two set-ups at once end with one secret.
    users.lockById(userId);
    AuthenticatorSecrets.NewSecret secret = secrets.create(userId, user.getEmail());
    Optional<UserAuthenticator> started = authenticators.findLockedByUserId(userId);
    if (started.isEmpty()) {
      authenticators.save(new UserAuthenticator(userId, secret.ciphertext(), clock.instant()));
    } else if (started.get().isConfirmed()) {
      throw new DomainException(
          IdentityErrorCode.SECOND_FACTOR_ALREADY_SET_UP,
          "An authenticator app is already set up. Turn it off first to change it.");
    } else {
      started.get().restart(secret.ciphertext(), clock.instant());
    }
    return secret.enrolment();
  }

  /**
   * Turns the second step on with the new app's first code.
   *
   * @param userId the signed-in person
   * @param code the code from the app
   * @return the recovery codes, shown only now
   * @throws DomainException with {@link IdentityErrorCode#INVALID_SECOND_FACTOR_CODE}, or {@link
   *     IdentityErrorCode#SECOND_FACTOR_NOT_SET_UP} when set-up was not started or ran out
   */
  @Transactional
  List<String> confirm(UUID userId, String code) {
    UserAuthenticator pending =
        authenticators
            .findLockedByUserId(userId)
            .filter(authenticator -> authenticator.isPending(clock.instant()))
            .orElseThrow(StaffAuthenticators::notSetUp);
    if (!acceptsAppCode(pending, code)) {
      throw wrongCode();
    }
    pending.confirm(clock.instant());
    events.publishEvent(AuditEvent.onUser("SECOND_FACTOR_TURNED_ON", userId));
    return replaceRecoveryCodes(userId);
  }

  /**
   * Turns the second step off.
   *
   * @param userId the signed-in person
   * @param code a code from the app, or a recovery code
   * @throws DomainException with {@link IdentityErrorCode#INVALID_SECOND_FACTOR_CODE}, {@link
   *     IdentityErrorCode#SECOND_FACTOR_NOT_SET_UP}, or {@link
   *     IdentityErrorCode#SECOND_FACTOR_REQUIRED_BY_RESTAURANT}
   */
  @Transactional
  public void turnOff(UUID userId, String code) {
    requireOn(userId);
    if (isRequired() && activeUser(userId).getStaffRole().isPresent()) {
      throw new DomainException(
          IdentityErrorCode.SECOND_FACTOR_REQUIRED_BY_RESTAURANT,
          "This restaurant requires an authenticator app. Ask an owner to reset yours instead.");
    }
    if (!accepts(userId, code)) {
      throw wrongCode();
    }
    remove(userId);
    events.publishEvent(AuditEvent.onUser("SECOND_FACTOR_TURNED_OFF", userId));
  }

  /**
   * Replaces a person's recovery codes; the old ones stop working.
   *
   * @param userId the signed-in person
   * @param code a code from the app
   * @return the new codes, shown only now
   * @throws DomainException with {@link IdentityErrorCode#INVALID_SECOND_FACTOR_CODE} or {@link
   *     IdentityErrorCode#SECOND_FACTOR_NOT_SET_UP}
   */
  @Transactional
  public List<String> newRecoveryCodes(UUID userId, String code) {
    requireOn(userId);
    if (!accepts(userId, code)) {
      throw wrongCode();
    }
    events.publishEvent(AuditEvent.onUser("SECOND_FACTOR_RECOVERY_CODES_REPLACED", userId));
    return replaceRecoveryCodes(userId);
  }

  /**
   * Removes a person's authenticator because someone allowed to asked, such as an owner after the
   * person lost their phone, and ends their sessions. The caller checks who may do that.
   *
   * @param user the person
   * @throws DomainException with {@link IdentityErrorCode#SECOND_FACTOR_NOT_SET_UP} when they have
   *     none
   */
  @Transactional
  void reset(User user) {
    requireOn(user.getId());
    remove(user.getId());
    user.revokeAccessTokens();
    refreshTokens.endAllSessions(user.getId());
    events.publishEvent(AuditEvent.onUser("SECOND_FACTOR_RESET", user.getId()));
  }

  /**
   * Removes a person's authenticator and recovery codes, if they have any.
   *
   * @param userId the person
   */
  @Transactional
  void remove(UUID userId) {
    authenticators.findLockedByUserId(userId).ifPresent(authenticators::delete);
    recoveryCodes.deleteAll(recoveryCodes.findByUserId(userId));
  }

  /**
   * Whether the current restaurant requires an authenticator app from all its staff.
   *
   * @return true when required
   */
  @Transactional(readOnly = true)
  public boolean isRequired() {
    return settings
        .findForCurrentTenant()
        .map(StaffSignInSettings::isSecondFactorRequired)
        .orElse(false);
  }

  /**
   * Chooses whether every owner, manager and staff member needs an authenticator app. Turning it on
   * reaches people already signed in when their access token is next renewed.
   *
   * @param ownerId the owner who chooses; they need an authenticator of their own first, so
   *     requiring it never stops their own work
   * @param required true to require it
   * @throws DomainException with {@link IdentityErrorCode#SECOND_FACTOR_NOT_SET_UP} when the owner
   *     has none
   */
  @Transactional
  public void require(UUID ownerId, boolean required) {
    if (required) {
      requireOn(ownerId);
    }
    StaffSignInSettings current =
        settings.findForCurrentTenant().orElseGet(StaffSignInSettings::new);
    if (current.isSecondFactorRequired() == required) {
      return;
    }
    current.requireSecondFactor(required);
    settings.save(current);
    events.publishEvent(
        new AuditEvent(
            required ? "STAFF_SECOND_FACTOR_REQUIRED" : "STAFF_SECOND_FACTOR_MADE_OPTIONAL",
            AuditEvent.Outcome.SUCCESS,
            null,
            "sign_in_settings",
            null));
  }

  /**
   * Encrypts the current restaurant's secrets again with the primary key, after a key rotation.
   *
   * @return how many were moved
   */
  @Transactional
  public int moveToPrimaryKey() {
    int moved = 0;
    for (UserAuthenticator authenticator : authenticators.findAllLocked()) {
      Optional<String> next =
          secrets.moveToPrimaryKey(authenticator.getUserId(), authenticator.getSecretCiphertext());
      if (next.isPresent()) {
        authenticator.moveTo(next.get());
        moved++;
      }
    }
    return moved;
  }

  private boolean accepts(UUID userId, String code) {
    Optional<UserAuthenticator> authenticator =
        authenticators.findLockedByUserId(userId).filter(UserAuthenticator::isConfirmed);
    if (authenticator.isEmpty()) {
      return false;
    }
    return APP_CODE.matcher(code).matches()
        ? acceptsAppCode(authenticator.get(), code)
        : useRecoveryCode(userId, code);
  }

  private boolean acceptsAppCode(UserAuthenticator authenticator, String code) {
    OptionalLong step =
        secrets.matchingStep(authenticator.getUserId(), authenticator.getSecretCiphertext(), code);
    return step.isPresent() && authenticator.use(step.getAsLong());
  }

  // The caller holds the authenticator's row lock, so one code is never used twice.
  private boolean useRecoveryCode(UUID userId, String code) {
    Optional<UserRecoveryCode> used =
        recoveryCodes.findByUserId(userId).stream()
            .filter(candidate -> codes.matches(code, candidate.getCodeHash()))
            .findFirst();
    used.ifPresent(recoveryCode -> {
      recoveryCodes.delete(recoveryCode);
      events.publishEvent(
          new AuditEvent(
              "SECOND_FACTOR_RECOVERY_CODE_USED",
              AuditEvent.Outcome.SUCCESS,
              userId,
              "user",
              userId.toString()));
    });
    return used.isPresent();
  }

  private List<String> replaceRecoveryCodes(UUID userId) {
    recoveryCodes.deleteAll(recoveryCodes.findByUserId(userId));
    List<RecoveryCodes.NewCode> issued = codes.generate();
    recoveryCodes.saveAll(
        issued.stream().map(code -> new UserRecoveryCode(userId, code.hash())).toList());
    return issued.stream().map(RecoveryCodes.NewCode::shown).toList();
  }

  private void requireOn(UUID userId) {
    if (!authenticators.existsByUserIdAndConfirmedAtIsNotNull(userId)) {
      throw notSetUp();
    }
  }

  private User activeUser(UUID userId) {
    return users
        .findByIdAndStatus(userId, UserStatus.ACTIVE)
        .orElseThrow(() ->
            new DomainException(
                IdentityErrorCode.INVALID_CREDENTIALS, "Sign in again to continue."));
  }

  private static DomainException notSetUp() {
    return new DomainException(
        IdentityErrorCode.SECOND_FACTOR_NOT_SET_UP, "Set up an authenticator app first.");
  }

  private static DomainException wrongCode() {
    return new DomainException(
        IdentityErrorCode.INVALID_SECOND_FACTOR_CODE, "The code is incorrect or was already used.");
  }

  /** The second step of a sign-in. */
  public enum SignInCheck {
    /** The person has no second step, or their code was right. */
    PASSED,
    /** The person has to send a code too. */
    CODE_MISSING,
    /** The code was wrong or used before. */
    CODE_WRONG
  }

  /**
   * Where a person stands with their second step.
   *
   * @param enabled whether sign-in asks for a code
   * @param required whether their restaurant requires it
   * @param recoveryCodesLeft how many unused recovery codes they have
   */
  public record Status(boolean enabled, boolean required, int recoveryCodesLeft) {}
}
