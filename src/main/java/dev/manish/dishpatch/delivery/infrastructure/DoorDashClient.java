package dev.manish.dishpatch.delivery.infrastructure;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;
import org.springframework.web.service.annotation.PutExchange;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * DoorDash's Drive API (v2), as a Spring HTTP service client. The base URL and the connect and read
 * timeouts come from {@code spring.http.serviceclient.doordash.*}. DoorDash publishes no supported
 * Java SDK. The paths and fields are those of its public API reference; only the fields Dishpatch
 * uses are here. Amounts are whole cents.
 */
@HttpExchange("/drive/v2")
interface DoorDashClient {

  /**
   * Asks what a delivery would cost and whether DoorDash makes it.
   *
   * @param authorization the signed token as {@code Bearer ...}
   * @param request the delivery
   * @return the delivery with status {@code quote}
   */
  @PostExchange("/quotes")
  Delivery quote(
      @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization, @RequestBody Request request);

  /**
   * Books a delivery. DoorDash refuses a second one with the same id (409).
   *
   * @param authorization the signed token as {@code Bearer ...}
   * @param request the delivery
   * @return the booked delivery
   */
  @PostExchange("/deliveries")
  Delivery create(
      @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization, @RequestBody Request request);

  /**
   * Reads a delivery.
   *
   * @param authorization the signed token as {@code Bearer ...}
   * @param externalDeliveryId the id it was booked with
   * @return the delivery
   */
  @GetExchange("/deliveries/{externalDeliveryId}")
  Delivery get(
      @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
      @PathVariable String externalDeliveryId);

  /**
   * Cancels a delivery, which DoorDash allows only until a driver is assigned (409 after that).
   *
   * @param authorization the signed token as {@code Bearer ...}
   * @param externalDeliveryId the id it was booked with
   * @return the cancelled delivery
   */
  @PutExchange("/deliveries/{externalDeliveryId}/cancel")
  Delivery cancel(
      @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
      @PathVariable String externalDeliveryId);

  /**
   * A delivery to quote or book.
   *
   * @param externalDeliveryId our id for it, unique in the developer account; a repeat is refused,
   *     so it also keeps a retry from booking twice
   * @param pickupAddress the restaurant's address on one line
   * @param pickupBusinessName the restaurant's name
   * @param pickupPhoneNumber the restaurant's phone, in E.164 form
   * @param pickupReferenceTag the order number, which the driver asks for at the counter
   * @param dropoffAddress the customer's address on one line
   * @param dropoffPhoneNumber who the driver calls about the drop-off, in E.164 form
   * @param dropoffContactGivenName the customer's name
   * @param dropoffInstructions the customer's note for the driver, or null for none
   * @param orderValue the food subtotal in cents
   * @param tip the whole tip in cents, which goes to the driver
   * @param pickupTime when the food is ready, or null for as soon as possible
   * @param items what the driver carries
   */
  @JsonNaming(SnakeCaseStrategy.class)
  record Request(
      String externalDeliveryId,
      String pickupAddress,
      String pickupBusinessName,
      String pickupPhoneNumber,
      String pickupReferenceTag,
      String dropoffAddress,
      String dropoffPhoneNumber,
      String dropoffContactGivenName,
      String dropoffInstructions,
      long orderValue,
      long tip,
      Instant pickupTime,
      List<Item> items) {

    /** Leaves the customer's details out of logs. */
    @Override
    public String toString() {
      return "Request[externalDeliveryId=%s]".formatted(externalDeliveryId);
    }
  }

  /**
   * One thing the driver carries.
   *
   * @param name its name
   * @param quantity how many
   */
  @JsonNaming(SnakeCaseStrategy.class)
  record Item(String name, int quantity) {}

  /**
   * The parts of DoorDash's answer that are used. DoorDash sends every field of the request back
   * and more; the application's own JSON rule would refuse those.
   *
   * @param externalDeliveryId our id for the delivery
   * @param deliveryStatus where it stands, such as {@code created}
   * @param fee what DoorDash charges the restaurant, in cents
   * @param tip the driver's tip, in cents, which DoorDash charges on top of its fee
   * @param trackingUrl the page where the customer follows the driver
   * @param supportReference what to quote to DoorDash's support
   * @param pickupTimeEstimated when the driver is expected at the restaurant
   * @param dropoffTimeEstimated when the order is expected at the customer's
   * @param cancellationReason why it was cancelled, such as {@code cancelled_by_creator}
   */
  @JsonNaming(SnakeCaseStrategy.class)
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Delivery(
      String externalDeliveryId,
      String deliveryStatus,
      Long fee,
      Long tip,
      String trackingUrl,
      String supportReference,
      Instant pickupTimeEstimated,
      Instant dropoffTimeEstimated,
      String cancellationReason) {}

  /**
   * How DoorDash explains a refusal.
   *
   * @param code the kind of refusal, such as {@code validation_error}
   * @param message an explanation in English, meant for finding the cause
   * @param fieldErrors the fields that were wrong, for a validation error
   */
  @JsonNaming(SnakeCaseStrategy.class)
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Problem(String code, String message, List<FieldError> fieldErrors) {

    /** Treats a missing list as empty. */
    public Problem {
      fieldErrors = fieldErrors == null ? List.of() : List.copyOf(fieldErrors);
    }
  }

  /**
   * One wrong field.
   *
   * @param field its name
   * @param error what is wrong with it
   */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record FieldError(String field, String error) {}
}
