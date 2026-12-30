package dev.manish.dishpatch.identity.application;

import java.util.List;
import java.util.stream.Stream;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * One-time codes for people without their authenticator app: how they look, and how they are hashed
 * and checked. Operators (KAN-199) and restaurant staff (KAN-182) get the same kind.
 */
final class RecoveryCodes {

  /** How many codes a person gets. */
  static final int COUNT = 10;

  private static final int LENGTH = 10;

  private final PasswordEncoder passwordEncoder;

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
    return passwordEncoder.matches(TypedCodes.normalize(typed), hash);
  }

  private NewCode newCode() {
    String code = TypedCodes.generate(LENGTH);
    return new NewCode(TypedCodes.shown(code), passwordEncoder.encode(code));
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
