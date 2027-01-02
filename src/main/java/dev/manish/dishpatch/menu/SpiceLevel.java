package dev.manish.dishpatch.menu;

import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/** How spicy a choice is: the chilis, none to three, that the kitchen's tickets show for it. */
public final class SpiceLevel {

  /** The most chilis. */
  public static final int MAX = 3;

  private static final Map<String, Integer> USUAL =
      Map.of(
          "mild", 0,
          "regular", 0,
          "medium", 1,
          "spicy", 2,
          "hot", 3,
          "very spicy", 3,
          "very hot", 3,
          "extra spicy", 3,
          "extra hot", 3);

  private static final Pattern SPICE_GROUP = Pattern.compile("(?i)spic|heat");
  private static final Pattern SPICE_CHOICE = Pattern.compile("(?i)\\bspicy\\b|^\\s*mild\\s*$");

  /** Not instantiated; the methods are static. */
  private SpiceLevel() {}

  /**
   * What a choice starts with until someone sets it, by its whole name. Nothing outside a group
   * about spice, where "Medium" is a size and "Hot" a drink.
   *
   * @param group the group's name
   * @param choices the names of the group's choices
   * @param choice the choice's name
   * @return the chilis, 0 to 3
   */
  public static int startOf(String group, Collection<String> choices, String choice) {
    boolean aboutSpice =
        SPICE_GROUP.matcher(group).find()
            || choices.stream().anyMatch(name -> SPICE_CHOICE.matcher(name).find());
    return aboutSpice ? usually(plain(choice)).orElse(0) : 0;
  }

  /** The chilis that a name usually stands for; empty for one that is no spice level. */
  static Optional<Integer> usually(String plain) {
    return Optional.ofNullable(USUAL.get(plain));
  }

  /** A name as it compares with another: in lower case, with single spaces. */
  static String plain(String name) {
    return name.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
  }
}
