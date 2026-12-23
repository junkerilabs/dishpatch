package dev.manish.dishpatch.shared.seed;

/**
 * One module's part of the demo data. Steps run in {@code @Order}: the tenant (100), its location
 * (200), its users (300), then the menu (400). Every step after the tenant runs with the demo
 * tenant bound. A step keeps what an earlier run made, so running the seed again changes nothing.
 */
public interface DemoSeedStep {

  /**
   * Makes this step's part unless it exists.
   *
   * @param demo what earlier steps built
   * @return the same, with what this step adds for later steps
   */
  DemoSeed seed(DemoSeed demo);
}
