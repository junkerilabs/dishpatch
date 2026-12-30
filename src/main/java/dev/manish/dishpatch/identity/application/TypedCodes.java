package dev.manish.dishpatch.identity.application;

import java.security.SecureRandom;
import java.util.Locale;

/** Random codes that a person reads in one place and types in another. */
final class TypedCodes {

  /** Letters and digits that cannot be mistaken for each other when copied by hand. */
  private static final char[] ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ".toCharArray();

  private static final SecureRandom RANDOM = new SecureRandom();

  /** Static helpers only. */
  private TypedCodes() {}

  /**
   * A new code, as hashed.
   *
   * @param length how many letters and digits, an even number; each adds five bits
   * @return the code without its dash
   */
  static String generate(int length) {
    char[] letters = new char[length];
    for (int i = 0; i < length; i++) {
      letters[i] = ALPHABET[RANDOM.nextInt(ALPHABET.length)];
    }
    return new String(letters);
  }

  /**
   * A code as people see it: in two halves with a dash between them.
   *
   * @param code the code
   * @return the code with its dash
   */
  static String shown(String code) {
    int half = code.length() / 2;
    return "%s-%s".formatted(code.substring(0, half), code.substring(half));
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
}
