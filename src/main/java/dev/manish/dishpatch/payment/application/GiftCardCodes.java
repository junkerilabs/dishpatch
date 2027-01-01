package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.payment.domain.GiftCard;
import dev.manish.dishpatch.shared.secrets.SecretCipher;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Makes and keeps the codes of gift cards (KAN-500). A code is money to whoever reads it, so it is
 * found by its hash and kept encrypted only to print the card's slip.
 */
@Component
class GiftCardCodes {

  /** How many letters and digits a code has: 80 random bits, which nobody guesses. */
  static final int LENGTH = 16;

  /** Without those that people mix up on paper: 0 and O, 1 and I. */
  private static final String SYMBOLS = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";

  private static final int SHOWN = 4;

  private final SecretCipher cipher;
  private final SecureRandom random = new SecureRandom();

  /**
   * Creates the keeper of codes.
   *
   * @param cipher encrypts them
   */
  GiftCardCodes(SecretCipher cipher) {
    this.cipher = cipher;
  }

  /** A new code to put on a card. */
  GiftCard.StoredCode next() {
    String code =
        random
            .ints(LENGTH, 0, SYMBOLS.length())
            .mapToObj(SYMBOLS::charAt)
            .map(String::valueOf)
            .collect(Collectors.joining());
    String hash = hash(code);
    return new GiftCard.StoredCode(
        hash, cipher.encrypt(code, context(hash)), code.substring(LENGTH - SHOWN));
  }

  /** What a card is found by, however staff typed its code. */
  static String hash(String typed) {
    return OpaqueTokens.hash(typed.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", ""));
  }

  /** A card's code as its slip shows it, in groups of four. */
  String read(GiftCard card) {
    return cipher
        .decrypt(card.getCodeEncrypted(), context(card.getCodeHash()))
        .replaceAll("(.{4})(?=.)", "$1-");
  }

  private static String context(String hash) {
    return "gift_cards:%s".formatted(hash);
  }
}
