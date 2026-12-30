package dev.manish.dishpatch.platform;

/** What the bound restaurant is called, for modules that name it to its own people. */
public interface RestaurantNames {

  /**
   * The bound restaurant's name.
   *
   * @return the name its customers read
   */
  String current();
}
