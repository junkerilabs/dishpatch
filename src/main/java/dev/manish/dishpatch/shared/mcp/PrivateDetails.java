package dev.manish.dishpatch.shared.mcp;

import com.google.i18n.phonenumbers.PhoneNumberMatch;
import com.google.i18n.phonenumbers.PhoneNumberUtil;
import com.google.i18n.phonenumbers.PhoneNumberUtil.Leniency;
import dev.manish.dishpatch.shared.logging.SensitiveDataMasker;
import java.util.Set;
import java.util.regex.Matcher;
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

  /**
   * Text of ours that only looks like a phone or card number, such as a coupon's code, or holds an
   * id for us alone.
   */
  private static final Set<String> OURS = Set.of("orderNumber", "code", "nextCursor");

  /** Stripe's, such as {@code pi_3PqLkS2eZvKYlo2C}. */
  private static final Pattern STRIPE_IDS =
      Pattern.compile(
          "\\b(?:acct|ba|card|ch|cs|cus|dp|du|evt|fee|in|pi|pm|po|py|pyr|re|seti|src|tr|txn)"
              + "_[A-Za-z0-9_]{8,}\\b");

  /** In any alphabet, and with spaces around the at sign, as people type them. */
  private static final Pattern EMAIL =
      Pattern.compile(
          "(?<![\\p{L}\\p{M}\\p{N}._%+'-])[\\p{L}\\p{M}\\p{N}._%+'-]++\\h*+@\\h*+"
              + "(?:[\\p{L}\\p{M}\\p{N}-]++\\.(?=[\\p{L}\\p{N}]))++\\p{L}[\\p{L}\\p{M}\\p{N}-]++");

  private static final PhoneNumberUtil PHONE_NUMBERS = PhoneNumberUtil.getInstance();

  /** Whose way of writing a number without a country code libphonenumber reads. */
  private static final String HOME = "US";

  /**
   * Eight digits or more with no more than spaces, dashes, dots and brackets between them, such as
   * another country's number without its plus sign. An extension goes with it.
   */
  private static final Pattern LONG_NUMBER =
      Pattern.compile(
          "\\(?\\p{Nd}(?:[\\p{Zs}\\p{Pd}.()]{0,3}+\\p{Nd}){7,}+(?:\\h?(?:x|ext\\.?)\\h?\\d{1,6})?");

  private static final String AMOUNT =
      "\\$\\d[\\d,]*+(?:\\.\\d\\d)?(?!\\d)|(?<![\\d.])\\d++\\.\\d{2,3} [A-Z]{3}\\b";

  private static final String MONTH = "(?:0?[1-9]|1[0-2])";
  private static final String DAY = "(?:0?[1-9]|[12]\\d|3[01])";
  private static final String YEAR = "(?:19|20)\\d\\d";

  /** Year, month or day first, with the same sign twice. */
  private static final String DATE =
      "(?<!\\d)(?<!\\d[-./])(?:%3$s([-./])%1$s\\1%2$s"
          .concat("|%1$s([-./])%2$s\\2%3$s|%2$s([-./])%1$s\\3%3$s)")
          .formatted(MONTH, DAY, YEAR)
          .concat("(?![-./]?\\d)");

  /** An order number of a location that starts at 1 each day, such as {@code MS-261219-7}. */
  private static final String DATED_ORDER =
      "\\b[A-Z]{1,5}-\\d\\d(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])-\\d{1,3}(?![-\\d])";

  private static final String UUIDS = "\\b\\p{XDigit}{8}(?:-\\p{XDigit}{4}){3}-\\p{XDigit}{12}\\b";

  /** What has as many digits as a phone number, and says that it is something else. */
  private static final Pattern NO_PHONE =
      Pattern.compile(String.join("|", DATE, AMOUNT, DATED_ORDER, UUIDS));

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
   * A text without such details. A tool that tells only the start of a text asks for this first,
   * since half a phone number no longer looks like one.
   *
   * @param text the text
   * @return the text with each replaced
   */
  public static String without(String text) {
    String masked = SensitiveDataMasker.mask(EMAIL.matcher(text).replaceAll(REMOVED));
    masked = STRIPE_IDS.matcher(masked).replaceAll(REMOVED);
    StringBuilder told = new StringBuilder(masked.length());
    Matcher other = NO_PHONE.matcher(masked);
    int from = 0;
    while (other.find()) {
      told.append(withoutPhones(masked.substring(from, other.start()))).append(other.group());
      from = other.end();
    }
    return told.append(withoutPhones(masked.substring(from))).toString();
  }

  /**
   * The long ones first, so that libphonenumber doesn't take a part of one for a number of ours.
   */
  private static String withoutPhones(String text) {
    String rest = LONG_NUMBER.matcher(text).replaceAll(REMOVED);
    StringBuilder told = new StringBuilder(rest.length());
    int from = 0;
    for (PhoneNumberMatch phone :
        PHONE_NUMBERS.findNumbers(rest, HOME, Leniency.POSSIBLE, Long.MAX_VALUE)) {
      told.append(rest, from, phone.start()).append(REMOVED);
      from = phone.end();
    }
    return told.append(rest, from, rest.length()).toString();
  }
}
