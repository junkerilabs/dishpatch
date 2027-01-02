package dev.manish.dishpatch.menu;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * How spicy the choices of a restaurant's menu are now, to tell how spicy a dish was ordered.
 *
 * @param byId the chilis of each choice in the groups that have any
 * @param byName the chilis of those still offered, by their name as {@link SpiceLevel#plain}
 */
public record SpiceChoices(Map<UUID, Integer> byId, Map<String, Integer> byName) {

  private static final Pattern PARTS = Pattern.compile("[\\n,;·|]+");
  private static final Pattern LABEL = Pattern.compile("^spic[a-z]*(?: level)? ?[:=-] ?");
  private static final Pattern SPICY = Pattern.compile(" spic[ey]$");

  /** Copies the maps. */
  public SpiceChoices {
    byId = Map.copyOf(byId);
    byName = Map.copyOf(byName);
  }

  /**
   * Reads the choices of the groups that have any chili.
   *
   * @param choices the choices
   * @return how spicy they are
   */
  public static SpiceChoices of(List<Choice> choices) {
    return new SpiceChoices(
        choices.stream().collect(Collectors.toMap(Choice::id, Choice::level)),
        choices.stream()
            .filter(Choice::offered)
            .collect(
                Collectors.toMap(
                    choice -> SpiceLevel.plain(choice.name()), Choice::level, Math::max)));
  }

  /**
   * How spicy a dish was ordered. An order that came by email, and staff who type, say it in the
   * note. There it counts only where the level stands by itself, such as "Very spicy" or "Spice
   * level: Medium": "not too spicy" is for the cook to read.
   *
   * @param choiceIds the choices made
   * @param note the note for the dish; empty for none
   * @return the chilis, 0 to 3; the most of them when it says several
   */
  public int levelOf(Collection<UUID> choiceIds, String note) {
    return Stream.concat(
            choiceIds.stream().map(id -> byId.getOrDefault(id, 0)),
            // A restaurant without chilis on its menu doesn't use them.
            byName.isEmpty() ? Stream.of() : PARTS.splitAsStream(note).map(this::said))
        .max(Integer::compare)
        .orElse(0);
  }

  private int said(String words) {
    String plain = LABEL.matcher(SpiceLevel.plain(words)).replaceFirst("");
    return named(plain).or(() -> named(SPICY.matcher(plain).replaceFirst(""))).orElse(0);
  }

  private Optional<Integer> named(String plain) {
    return Optional.ofNullable(byName.get(plain)).or(() -> SpiceLevel.usually(plain));
  }

  /**
   * A choice in a group that has chilis.
   *
   * @param id the choice
   * @param name its name
   * @param level its chilis, 0 to 3
   * @param offered whether it is still on the menu
   */
  public record Choice(UUID id, String name, int level, boolean offered) {}
}
