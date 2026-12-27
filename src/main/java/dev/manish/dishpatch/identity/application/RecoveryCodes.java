package dev.manish.dishpatch.identity.application;

import java.security.SecureRandom;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * One-time codes for people without their authenticator app: how they look, and how they are hashed
 * and checked. Operators (KAN-199) and restaurant staff (KAN-182) get the same kind.
 */
final class RecoveryCodes {

  /** How many codes a person gets. */
  static final int COUNT = 10;

  /** Letters and digits that cannot be mistaken for each other when copied by hand. */
  private static final char[] ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ".toCharArray();

  private static final int HALF_LENGTH = 5;

  private final PasswordEncoder passwordEncoder;
  private final SecureRandom random = new SecureRandom();

  /**
   * Creates the codes.
   *
   * @param passwordEncoder hashes the codes, like passwords
   */
  RecoveryCodes(PasswordEncoder passwordEncoder) {
    this.passwordEncoder = passwordEncoder;
  }

  /**
   * A new set of codes.
   *
   * @return the codes
   */
  List<NewCode> generate() {
    return Stream.generate(this::newCode).limit(COUNT).toList();
  }

  /**
   * Whether a typed code is the one a hash was made from.
   *
   * @param typed the code as typed, with or without the dash, in any case
   * @param hash the stored hash
   * @return true when it matches
   */
  boolean matches(String typed, String hash) {
    return passwordEncoder.matches(normalize(typed), hash);
  }

  /**
   * A code as hashed: upper case, without the dash or spaces.
   *
   * @param typed the code as typed
   * @return the code to check
   */
  static String normalize(String typed) {
    return typed.replace("-", "").replace(" ", "").toUpperCase(Locale.ROOT);
  }

  private NewCode newCode() {
    char[] letters = new char[HALF_LENGTH * 2];
    for (int i = 0; i < letters.length; i++) {
      letters[i] = ALPHABET[random.nextInt(ALPHABET.length)];
    }
    String code = new String(letters);
    return new NewCode(
        "%s-%s".formatted(code.substring(0, HALF_LENGTH), code.substring(HALF_LENGTH)),
        passwordEncoder.encode(code));
  }

  /**
   * A new code.
   *
   * @param shown the code as the person sees it, once
   * @param hash what is stored
   */
  record NewCode(String shown, String hash) {

    @Override
    public String toString() {
      return "NewCode[hidden]";
    }
  }
}
