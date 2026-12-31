package dev.manish.dishpatch.platform;

/** The bound restaurant's name, for what goes out in its name, such as its guests' emails. */
public interface RestaurantNames {

  /**
   * The name of the restaurant bound to the caller.
   *
   * @return the name people read
   * @throws IllegalStateException when no restaurant is bound, or it is gone
   */
  String currentName();
}
