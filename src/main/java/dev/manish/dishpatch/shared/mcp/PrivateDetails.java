package dev.manish.dishpatch.shared.mcp;

import dev.manish.dishpatch.shared.logging.SensitiveDataMasker;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.StringNode;

/**
 * Takes out what no assistant may read, whoever asks (KAN-398): how to reach a person, where they
 * live, their birthday, cards and bank accounts, devices, and any ids. Every answer passes here, so
 * a tool that forgets one of these still doesn't tell it.
 *
 * <p>A field that is named after such a detail goes with all that is in it. In every other text,
 * what looks like an email address, a phone or card number, a secret or an id of Stripe's is
 * replaced, since a guest may have typed one into a note. A street address inside such a text can't
 * be told from other words and stays.
 */
public final class PrivateDetails {

  private static final String REMOVED = SensitiveDataMasker.REPLACEMENT;

  /** Whole words of a field's name, such as the last one of {@code guestEmail}. */
  private static final Pattern PRIVATE_NAME =
      Pattern.compile(
          "(?i)(?:.*(?:email|phone|address|street|postal|birth|instructions|userAgent|last4"
              + "|stripe|provider|external).*)|.*(?-i:Id|Ids|Ip|Device|Card|Bank)"
              + "|id|ids|ip|zip|line1|line2|device|card|bank");

  /** Text of ours that only looks like a phone or card number, or holds an id for us alone. */
  private static final Set<String> OURS = Set.of("orderNumber", "nextCursor");

  /** Stripe's, such as {@code pi_3PqLkS2eZvKYlo2C}. */
  private static final Pattern STRIPE_IDS =
      Pattern.compile(
          "\\b(?:acct|ba|card|ch|cs|cus|dp|du|evt|fee|in|pi|pm|po|py|pyr|re|seti|src|tr|txn)"
              + "_[A-Za-z0-9_]{8,}\\b");

  /** Ten digits, or eleven with the country's, that nobody put spaces or dashes in. */
  private static final Pattern BARE_PHONE = Pattern.compile("(?<![\\w-])1?[2-9]\\d{9}(?![\\w-])");

  private PrivateDetails() {}

  /**
   * Whether a field's name says that it holds such a detail.
   *
   * @param name the name
   * @return true when no answer may have it
   */
  public static boolean isPrivate(String name) {
    return PRIVATE_NAME.matcher(name).matches();
  }

  /**
   * Takes the details out of an answer.
   *
   * @param node the answer, changed in place
   */
  static void removeFrom(JsonNode node) {
    if (node instanceof ObjectNode object) {
      object.properties().removeIf(field -> isPrivate(field.getKey()));
      object
          .properties()
          .forEach(field -> {
            if (field.getValue().isString() && !OURS.contains(field.getKey())) {
              field.setValue(StringNode.valueOf(without(field.getValue().asString())));
            }
          });
    }
    if (node.isArray()) {
      for (int i = 0; i < node.size(); i++) {
        if (node.get(i).isString()) {
          node.asArray().set(i, StringNode.valueOf(without(node.get(i).asString())));
        }
      }
    }
    node.forEach(PrivateDetails::removeFrom);
  }

  /**
   * A text without such details.
   *
   * @param text the text
   * @return the text with each replaced
   */
  static String without(String text) {
    String masked = SensitiveDataMasker.mask(text);
    masked = BARE_PHONE.matcher(masked).replaceAll(REMOVED);
    return STRIPE_IDS.matcher(masked).replaceAll(REMOVED);
  }
}
