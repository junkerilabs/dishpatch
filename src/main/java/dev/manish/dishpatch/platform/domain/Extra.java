package dev.manish.dishpatch.platform.domain;

import dev.manish.dishpatch.shared.security.DeviceKind;

/** What a restaurant can pay for beside its locations' plans (KAN-412). */
public enum Extra {
  /** The restaurant's own app for its customers; one covers all its locations. */
  CUSTOMER_APP("customer app", false),
  /** Tills at a location. */
  TILL("till", true),
  /** Kitchen screens at a location. */
  KITCHEN_SCREEN("kitchen screen", true);

  private final String words;
  private final boolean perLocation;

  Extra(String words, boolean perLocation) {
    this.words = words;
    this.perLocation = perLocation;
  }

  /**
   * The extra a device needs.
   *
   * @param kind the device
   * @return the extra
   */
  public static Extra of(DeviceKind kind) {
    return switch (kind) {
      case TILL -> TILL;
      case KITCHEN -> KITCHEN_SCREEN;
    };
  }

  /**
   * What people call it, in the middle of a sentence.
   *
   * @return the words, such as {@code kitchen screen}
   */
  public String words() {
    return words;
  }

  /**
   * Whether it belongs to one location, or to the whole restaurant.
   *
   * @return true for one location
   */
  public boolean perLocation() {
    return perLocation;
  }
}
