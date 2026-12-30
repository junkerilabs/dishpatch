package dev.manish.dishpatch.identity.domain;

/**
 * How many tills and kitchen screens a location may have, and has.
 *
 * @param limit how many it may have paired at once
 * @param paired how many it has, which is more than the limit when that was lowered
 */
public record DeviceAllowance(int limit, int paired) {

  /**
   * Whether one more device may be paired.
   *
   * @return true while the location has fewer than its limit
   */
  public boolean hasRoom() {
    return paired < limit;
  }
}
