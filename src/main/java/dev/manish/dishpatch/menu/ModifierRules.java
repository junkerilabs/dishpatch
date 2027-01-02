package dev.manish.dishpatch.menu;

/**
 * The selection rules of a modifier group (KAN-89), shared by menu management and order validation,
 * so the storefront and checkout agree on what a customer may pick.
 */
public final class ModifierRules {

  /** The most choices a group may offer or require. */
  public static final int CHOICES_MAX = 50;

  /** Not instantiated; the methods are static. */
  private ModifierRules() {}

  /**
   * Whether limits can be met by the choices a group offers: the minimum is not above the maximum,
   * and neither is above the number of choices. Where a choice may be picked more than once
   * (KAN-503), only the minimum has to be met by different ones.
   *
   * @param minChoices the fewest choices a customer must pick
   * @param maxChoices the most a customer may pick, or {@code null} for no limit
   * @param offered how many choices the group offers
   * @param repeatable whether a choice may be picked more than once
   * @return true when a customer can always pick within the limits
   */
  public static boolean canBeMet(
      int minChoices, Integer maxChoices, int offered, boolean repeatable) {
    if (minChoices < 0 || minChoices > offered) {
      return false;
    }
    int most = repeatable && offered > 0 ? CHOICES_MAX : offered;
    return maxChoices == null || (maxChoices >= minChoices && maxChoices <= most);
  }

  /**
   * Whether a number of picked choices is within a group's limits.
   *
   * @param minChoices the fewest choices a customer must pick
   * @param maxChoices the most a customer may pick, or {@code null} for no limit but {@link
   *     #CHOICES_MAX}, which a choice that may be picked more than once can reach
   * @param picked how many the customer picked
   * @return true when the pick is allowed
   */
  public static boolean allows(int minChoices, Integer maxChoices, int picked) {
    return picked >= minChoices && picked <= (maxChoices == null ? CHOICES_MAX : maxChoices);
  }
}
