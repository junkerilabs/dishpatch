package dev.manish.dishpatch.order.domain;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * A guest's name as another place wrote it, made fit to call out (KAN-506). Staff type into the
 * name field of a till whatever they need to see, such as {@code Cal [DoorDash]} or a phone number,
 * and a program that shortens a last name makes {@code Cal [.} of it. Nothing is guessed: what
 * isn't part of a name is taken off, and what is left stays as it was written.
 *
 * @param name the name; empty when that place gave none, and {@value #NOBODY} when what it gave
 *     holds no name
 * @param tag what stood in brackets beside the name, for the order's note; empty for none
 */
public record GuestName(Optional<String> name, Optional<String> tag) {

  /** Who an order is for when something was typed, but no name. */
  public static final String NOBODY = "Guest";

  /** Text in brackets, also when the closing one is missing or cut off. */
  private static final Pattern BRACKETED = Pattern.compile("[\\[({<]([^\\])}>]*)[\\])}>]?");

  private static final Pattern PHONE_OR_EMAIL = Pattern.compile(".*(\\d{3}|@).*");
  private static final Pattern SPACES = Pattern.compile("[\\s\\p{Z}]+");
  private static final Pattern SUFFIX = Pattern.compile("(?i)(jr|sr|ii|iii|iv)\\.?");

  /** What may stand at the ends of a word of a name: a letter, an accent on one, or a digit. */
  private static final String PART = "\\p{L}\\p{M}\\p{N}";

  private static final Pattern BEFORE = Pattern.compile("^[^" + PART + "]+");
  private static final Pattern AFTER = Pattern.compile("[^" + PART + ".']+$");
  private static final Pattern DOTS = Pattern.compile("[.']{2,}$");
  private static final Pattern SHOUTED =
      Pattern.compile("(?<![\\p{L}\\p{M}])\\p{Lu}[\\p{Lu}\\p{M}]*");

  /**
   * Reads what was sent.
   *
   * @param sent the name as that place has it, or null
   * @return the name and the tag
   */
  public static GuestName of(@Nullable String sent) {
    if (sent == null || sent.isBlank()) {
      return new GuestName(Optional.empty(), Optional.empty());
    }
    String text = Normalizer.normalize(sent, Normalizer.Form.NFC).replace('’', '\'');
    String tag =
        BRACKETED
            .matcher(text)
            .results()
            .map(found -> String.join(" ", words(found.group(1))))
            .filter(words -> !words.isEmpty())
            .collect(Collectors.joining(", "));
    List<String> words = words(firstNameFirst(BRACKETED.matcher(text).replaceAll(" ")));
    String name = readable(String.join(" ", words));
    return new GuestName(
        Optional.of(name.isEmpty() ? NOBODY : name),
        Optional.of(tag).filter(text2 -> !text2.isEmpty()));
  }

  /** {@code Smith, Leila} is how tills file a person; {@code Sam Lee, Jr.} is not. */
  private static String firstNameFirst(String text) {
    int comma = text.indexOf(',');
    if (comma < 0 || comma != text.lastIndexOf(',')) {
      return text;
    }
    List<String> last = words(text.substring(0, comma));
    List<String> first = words(text.substring(comma + 1));
    return last.isEmpty() || first.isEmpty() || SUFFIX.matcher(first.getFirst()).matches()
        ? text
        : String.join(" ", first) + " " + String.join(" ", last);
  }

  /** The words that say something, without a phone number, an email or loose punctuation. */
  private static List<String> words(String text) {
    List<String> words = new ArrayList<>();
    for (String word : SPACES.split(text.strip(), -1)) {
      if (PHONE_OR_EMAIL.matcher(word).matches()) {
        continue;
      }
      String bare = AFTER.matcher(BEFORE.matcher(word).replaceFirst("")).replaceFirst("");
      bare = DOTS.matcher(bare).replaceFirst("");
      if (!bare.isEmpty()) {
        words.add(bare);
      }
    }
    return words;
  }

  /**
   * A name in capitals throughout, as some tills write it, in ordinary letters. Two letters may be
   * initials, so they stay.
   */
  private static String readable(String name) {
    if (!name.equals(name.toUpperCase(Locale.ROOT)) || name.equals(name.toLowerCase(Locale.ROOT))) {
      return name;
    }
    return SHOUTED.matcher(name).replaceAll(GuestName::capitalized);
  }

  private static String capitalized(MatchResult word) {
    String letters = word.group();
    return letters.length() <= 2
        ? letters
        : letters.substring(0, 1) + letters.substring(1).toLowerCase(Locale.ROOT);
  }
}
