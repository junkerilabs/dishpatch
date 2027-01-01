package dev.manish.dishpatch.identity;

import java.util.UUID;

/** The paired devices that bring a location's orders to its kitchen (KAN-462). */
public interface KitchenLinks {

  /**
   * Notes that a device is running and brings the kitchen its orders.
   *
   * @param deviceId the device
   */
  void heardFrom(UUID deviceId);

  /**
   * Notes that a device no longer brings the kitchen its orders.
   *
   * @param deviceId the device
   */
  void stopped(UUID deviceId);
}
