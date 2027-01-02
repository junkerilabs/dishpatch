package dev.manish.dishpatch.architecture;

import java.util.Map;
import java.util.Set;

/**
 * The approved modules and the dependencies each one may have on others.
 *
 * <p>This is the executable copy of the table in {@code docs/decisions/0002-modular-monolith.md}.
 * Change both together, through an ADR update.
 */
final class Modules {

  /** Building blocks every module may use; it depends on no module itself. */
  static final String SHARED = "shared";

  /**
   * Allowed dependencies per module, beyond {@link #SHARED} and the module itself. A module may use
   * only the public package (the module's root package) of the modules listed here.
   */
  static final Map<String, Set<String>> ALLOWED_DEPENDENCIES =
      Map.ofEntries(
          Map.entry(SHARED, Set.of()),
          Map.entry("identity", Set.of()),
          Map.entry("platform", Set.of("identity", "pricing")),
          Map.entry("location", Set.of("identity", "platform", "pricing")),
          Map.entry("menu", Set.of("location")),
          Map.entry("pricing", Set.of()),
          Map.entry("coupon", Set.of("location", "pricing")),
          Map.entry("loyalty", Set.of("identity", "location")),
          Map.entry("cart", Set.of("menu", "location", "pricing", "coupon", "loyalty")),
          Map.entry(
              "order",
              Set.of(
                  "identity",
                  "location",
                  "menu",
                  "cart",
                  "pricing",
                  "coupon",
                  "loyalty",
                  "timeclock")),
          Map.entry(
              "payment", Set.of("identity", "order", "location", "pricing", "coupon", "loyalty")),
          Map.entry("delivery", Set.of("order", "location")),
          Map.entry("printing", Set.of("order", "payment", "location", "menu")),
          Map.entry("review", Set.of("location")),
          Map.entry("reservation", Set.of("location")),
          Map.entry("inquiry", Set.of("location")),
          Map.entry("timeclock", Set.of("identity", "location")),
          Map.entry(
              "notification",
              Set.of(
                  "identity",
                  "platform",
                  "location",
                  "order",
                  "payment",
                  "delivery",
                  "reservation",
                  "printing",
                  "inquiry")),
          Map.entry(
              "marketing",
              Set.of("identity", "platform", "location", "menu", "coupon", "notification")));

  private Modules() {}

  static boolean isModule(String name) {
    return ALLOWED_DEPENDENCIES.containsKey(name);
  }

  static boolean mayDependOn(String module, String target) {
    return module.equals(target)
        || SHARED.equals(target)
        || ALLOWED_DEPENDENCIES.getOrDefault(module, Set.of()).contains(target);
  }
}
