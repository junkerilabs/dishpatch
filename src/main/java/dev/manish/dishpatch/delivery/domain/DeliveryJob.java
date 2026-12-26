package dev.manish.dishpatch.delivery.domain;

import dev.manish.dishpatch.shared.Money;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * What a provider's driver is asked to do: take one order from the restaurant to the customer.
 *
 * @param externalId our id for the delivery, unique at the provider
 * @param orderNumber the number the driver asks for at the counter
 * @param pickup the restaurant
 * @param dropoff the customer
 * @param instructions the customer's note for the driver; empty for none
 * @param orderValue the food subtotal
 * @param tip the driver's tip
 * @param readyAt when the food is ready, or empty when it is ready now
 * @param items what the driver carries
 */
public record DeliveryJob(
    String externalId,
    String orderNumber,
    Stop pickup,
    Stop dropoff,
    String instructions,
    Money orderValue,
    Money tip,
    Optional<Instant> readyAt,
    List<Item> items) {

  /** Checks the parts are present and copies the items. */
  public DeliveryJob {
    Objects.requireNonNull(externalId, "externalId");
    Objects.requireNonNull(orderNumber, "orderNumber");
    Objects.requireNonNull(pickup, "pickup");
    Objects.requireNonNull(dropoff, "dropoff");
    Objects.requireNonNull(instructions, "instructions");
    Objects.requireNonNull(orderValue, "orderValue");
    Objects.requireNonNull(tip, "tip");
    Objects.requireNonNull(readyAt, "readyAt");
    items = List.copyOf(items);
  }

  /** Leaves the customer's details out of logs. */
  @Override
  public String toString() {
    return "DeliveryJob[externalId=%s, orderNumber=%s]".formatted(externalId, orderNumber);
  }

  /**
   * A place the driver goes to.
   *
   * @param name who is there
   * @param address the address on one line
   * @param phone the phone number there, in E.164 form
   */
  public record Stop(String name, String address, String phone) {

    /** Checks the parts are present. */
    public Stop {
      Objects.requireNonNull(name, "name");
      Objects.requireNonNull(address, "address");
      Objects.requireNonNull(phone, "phone");
    }
  }

  /**
   * Some of what the driver carries.
   *
   * @param name what it is
   * @param quantity how many
   */
  public record Item(String name, int quantity) {}
}
