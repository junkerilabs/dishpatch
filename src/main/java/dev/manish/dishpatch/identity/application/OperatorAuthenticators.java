package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.OperatorRecoveryCode;
import dev.manish.dishpatch.identity.domain.OperatorTotpEnrolment;
import dev.manish.dishpatch.identity.infrastructure.OperatorRecoveryCodeRepository;
import dev.manish.dishpatch.identity.infrastructure.OperatorTotpEnrolmentRepository;
import dev.manish.dishpatch.shared.Branding;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.secrets.SecretCipher;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

/**
 * Operators' authenticator apps and recovery codes (KAN-199): what is stored and how a code is
 * checked. Who may do what, lockouts and audit entries are {@link OperatorSignInService}'s.
 */
public class OperatorAuthenticators {

  /** How many recovery codes an operator gets. */
  static final int RECOVERY_CODE_COUNT = 10;

  /** Letters and digits that cannot be mistaken for each other when copied by hand. */
  private static final char[] RECOVERY_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ".toCharArray();

  private static final int RECOVERY_HALF_LENGTH = 5;

  /** How long an unconfirmed secret can be confirmed for (KAN-246). */
  static final Duration PENDING_TIME_TO_LIVE = Duration.ofMinutes(10);

  /** The most enrolment starts one operator gets in {@link #START_WINDOW} (KAN-246). */
  static final int MAX_STARTS_PER_WINDOW = 5;

  /** The enrolment restart-limit window (KAN-246). */
  static final Duration START_WINDOW = Duration.ofHours(1);

  private final OperatorTotpEnrolmentRepository enrolments;
  private final OperatorRecoveryCodeRepository recoveryCodes;
  private final SecretCipher cipher;
  private final PasswordEncoder passwordEncoder;
  private final Clock clock;
  private final TotpCodes totp;
  private final SecureRandom random = new SecureRandom();

  /**
   * Creates the store.
   *
   * @param enrolments the authenticator table
   * @param recoveryCodes the recovery code table
   * @param cipher encrypts the shared secrets
   * @param passwordEncoder hashes the recovery codes
   * @param clock the time a code is checked against
   * @param branding the name an authenticator app shows above the code
   */
  OperatorAuthenticators(
      OperatorTotpEnrolmentRepository enrolments,
      OperatorRecoveryCodeRepository recoveryCodes,
      SecretCipher cipher,
      PasswordEncoder passwordEncoder,
      Clock clock,
      Branding branding) {
    this.enrolments = enrolments;
    this.recoveryCodes = recoveryCodes;
    this.cipher = cipher;
    this.passwordEncoder = passwordEncoder;
    this.clock = clock;
    this.totp = new TotpCodes(branding.name());
  }

  /**
   * Whether an operator has a confirmed authenticator.
   *
   * @param operatorId the operator
   * @return true once confirmed
   */
  @Transactional(readOnly = true)
  public boolean isEnrolled(UUID operatorId) {
    return enrolments.existsByOperatorIdAndConfirmedAtIsNotNull(operatorId);
  }

  /**
   * Whether an operator started setting up an authenticator and has not yet confirmed it.
   *
   * @param operatorId the operator
   * @return true while an enrolment waits for its first code
   */
  @Transactional(readOnly = true)
  public boolean isEnrolmentStarted(UUID operatorId) {
    Instant now = clock.instant();
    return enrolments
        .findByOperatorId(operatorId)
        .filter(enrolment -> !enrolment.isConfirmed() && !enrolment.isPendingExpired(now))
        .isPresent();
  }

  /**
   * Starts, or starts over, an enrolment with a new secret.
   *
   * @param operatorId the operator
   * @param email the operator's email, the account name the app shows
   * @return what the operator adds to the app, and whether it replaced a pending secret
   * @throws DomainException with {@code ENROLMENT_RESTART_LIMITED} when the operator started
   *     enrolment too often in the window (KAN-246); the pending secret is left as it was
   */
  @Transactional
  public StartedEnrolment start(UUID operatorId, String email) {
    Instant now = clock.instant();
    Instant pendingExpiresAt = now.plus(PENDING_TIME_TO_LIVE);
    byte[] secret = totp.newSecret();
    String ciphertext = cipher.encrypt(totp.encode(secret), context(operatorId));
    boolean restarted =
        enrolments
            .findByOperatorId(operatorId)
            .map(enrolment -> {
              if (!enrolment.recordStart(now, START_WINDOW, MAX_STARTS_PER_WINDOW)) {
                throw new DomainException(
                    IdentityErrorCode.ENROLMENT_RESTART_LIMITED,
                    "Authenticator set-up was restarted too often. Try again later.");
              }
              boolean replacing = !enrolment.isConfirmed();
              enrolment.replaceSecret(ciphertext, pendingExpiresAt);
              enrolments.clearLastUsedStep(enrolment.getId());
              return replacing;
            })
            .orElseGet(() -> {
              enrolments.save(
                  new OperatorTotpEnrolment(operatorId, ciphertext, pendingExpiresAt, now));
              return false;
            });
    String uri = totp.otpauthUri(email, secret);
    return new StartedEnrolment(
        new Enrolment(totp.encode(secret), uri, TotpCodes.qrCode(uri)), restarted);
  }

  /**
   * Confirms a started enrolment with a code from the app and issues new recovery codes.
   *
   * @param operatorId the operator
   * @param code the code the operator typed
   * @return the recovery codes, shown once; empty when there is no unconfirmed enrolment or the
   *     code is wrong
   */
  @Transactional
  public Optional<List<String>> confirm(UUID operatorId, String code) {
    Instant now = clock.instant();
    Optional<OperatorTotpEnrolment> pending =
        enrolments
            .findByOperatorId(operatorId)
            .filter(enrolment -> !enrolment.isConfirmed() && !enrolment.isPendingExpired(now));
    if (pending.isEmpty() || !accept(pending.get(), code)) {
      return Optional.empty();
    }
    // The update that records the step cleared the session, so the enrolment is loaded again.
    enrolments.findByOperatorId(operatorId).orElseThrow().confirm(clock.instant());
    return Optional.of(issueRecoveryCodes(operatorId));
  }

  /**
   * Checks a code from a confirmed authenticator. Each code works once.
   *
   * @param operatorId the operator
   * @param code the code the operator typed
   * @return true when the code is right and was not used before
   */
  @Transactional
  public boolean verify(UUID operatorId, String code) {
    return enrolments
        .findByOperatorId(operatorId)
        .filter(OperatorTotpEnrolment::isConfirmed)
        .map(enrolment -> accept(enrolment, code))
        .orElse(false);
  }

  /**
   * Uses one of an operator's recovery codes.
   *
   * @param operatorId the operator
   * @param code the code the operator typed, with or without the dash, in any case
   * @return true when the code matched an unused one, which is now used
   */
  @Transactional
  public boolean useRecoveryCode(UUID operatorId, String code) {
    String typed = normalizeRecoveryCode(code);
    for (OperatorRecoveryCode candidate : recoveryCodes.findUnused(operatorId)) {
      if (passwordEncoder.matches(typed, candidate.getCodeHash())) {
        return recoveryCodes.use(candidate.getId(), clock.instant()) == 1;
      }
    }
    return false;
  }

  /**
   * How many unused recovery codes an operator has left.
   *
   * @param operatorId the operator
   * @return the count
   */
  @Transactional(readOnly = true)
  public int recoveryCodesLeft(UUID operatorId) {
    return recoveryCodes.findUnused(operatorId).size();
  }

  /**
   * Issues a fresh set of recovery codes, invalidating every old one (KAN-247). The caller proves
   * the second factor first and audits the regeneration.
   *
   * @param operatorId the operator
   * @return the new codes, shown once
   */
  @Transactional
  public List<String> regenerateRecoveryCodes(UUID operatorId) {
    return issueRecoveryCodes(operatorId);
  }

  /**
   * Removes an operator's authenticator and recovery codes, so they enrol again at next sign-in.
   *
   * @param operatorId the operator
   * @return true when there was an authenticator to remove
   */
  @Transactional
  public boolean reset(UUID operatorId) {
    recoveryCodes.deleteByOperatorId(operatorId);
    return enrolments.deleteByOperatorId(operatorId) > 0;
  }

  /**
   * Encrypts again with the primary key every secret an older key encrypted, so after a key
   * rotation the old key can be removed (docs/operations/secret-encryption.md).
   *
   * @return how many secrets were encrypted again
   */
  @Transactional
  public int moveAllToPrimaryKey() {
    int moved = 0;
    for (OperatorTotpEnrolment enrolment : enrolments.findAll()) {
      String ciphertext = enrolment.getSecretCiphertext();
      if (!cipher.isOnPrimaryKey(ciphertext)) {
        moved +=
            enrolments.reencrypt(
                enrolment.getId(),
                ciphertext,
                cipher.reencrypt(ciphertext, context(enrolment.getOperatorId())));
      }
    }
    return moved;
  }

  private boolean accept(OperatorTotpEnrolment enrolment, String code) {
    byte[] secret =
        totp.decode(
            cipher.decrypt(enrolment.getSecretCiphertext(), context(enrolment.getOperatorId())));
    OptionalLong step = totp.matchingStep(secret, code, clock.instant());
    return step.isPresent() && enrolments.useStep(enrolment.getOperatorId(), step.getAsLong()) == 1;
  }

  private List<String> issueRecoveryCodes(UUID operatorId) {
    recoveryCodes.deleteByOperatorId(operatorId);
    List<String> codes = new ArrayList<>(RECOVERY_CODE_COUNT);
    List<OperatorRecoveryCode> rows = new ArrayList<>(RECOVERY_CODE_COUNT);
    for (int i = 0; i < RECOVERY_CODE_COUNT; i++) {
      String code = newRecoveryCode();
      codes.add(code);
      rows.add(new OperatorRecoveryCode(operatorId, passwordEncoder.encode(code)));
    }
    recoveryCodes.saveAll(rows);
    return codes.stream()
        .map(code ->
            "%s-%s"
                .formatted(
                    code.substring(0, RECOVERY_HALF_LENGTH), code.substring(RECOVERY_HALF_LENGTH)))
        .toList();
  }

  private String newRecoveryCode() {
    char[] code = new char[RECOVERY_HALF_LENGTH * 2];
    for (int i = 0; i < code.length; i++) {
      code[i] = RECOVERY_ALPHABET[random.nextInt(RECOVERY_ALPHABET.length)];
    }
    return new String(code);
  }

  /**
   * A recovery code as stored: upper case, without the dash or spaces.
   *
   * @param code the code as typed
   * @return the code to check
   */
  static String normalizeRecoveryCode(String code) {
    return code.replace("-", "").replace(" ", "").toUpperCase(Locale.ROOT);
  }

  /** Binds a ciphertext to its operator, so one operator's secret cannot be copied to another. */
  private static String context(UUID operatorId) {
    return "operator_totp_enrolments.secret_ciphertext:%s".formatted(operatorId);
  }

  /**
   * A started enrolment.
   *
   * @param enrolment what the operator adds to the app
   * @param restarted true when it replaced a pending secret, for the audit log (KAN-246)
   */
  public record StartedEnrolment(Enrolment enrolment, boolean restarted) {}

  /**
   * What an operator adds to an authenticator app.
   *
   * @param secret the shared secret in Base32, for typing in by hand
   * @param otpauthUri the otpauth link
   * @param qrCode the link as a QR code, a PNG data URL
   */
  public record Enrolment(String secret, String otpauthUri, String qrCode) {

    @Override
    public String toString() {
      return "Enrolment[secret=hidden]";
    }
  }
}
