package dev.manish.dishpatch.platform;

import java.util.Optional;

/** How the bound restaurant's website looks, for what should look like it, such as its emails. */
public interface RestaurantLooks {

  /**
   * The look of the restaurant bound to the caller.
   *
   * @return the look visitors of its website see
   * @throws IllegalStateException when no restaurant is bound, or it is gone
   */
  RestaurantLook currentLook();

  /**
   * A website's theme and the restaurant's own logo and color on it.
   *
   * @param theme the theme's name, such as {@code HIMAL}
   * @param logoUrl the logo's {@code https} address
   * @param brandColor the restaurant's own main color as {@code #rrggbb}
   */
  record RestaurantLook(String theme, Optional<String> logoUrl, Optional<String> brandColor) {}
}
