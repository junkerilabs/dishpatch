package dev.manish.dishpatch.delivery.infrastructure;

import dev.manish.dishpatch.delivery.domain.DeliveryJob;
import dev.manish.dishpatch.delivery.domain.DeliveryReport;
import dev.manish.dishpatch.delivery.infrastructure.DoorDashClient.Delivery;
import dev.manish.dishpatch.delivery.infrastructure.DoorDashClient.Problem;
import dev.manish.dishpatch.delivery.infrastructure.DoorDashClient.Request;
import dev.manish.dishpatch.delivery.infrastructure.DoorDashException.Refusal;
import dev.manish.dishpatch.location.IntegrationCredentials;
import dev.manish.dishpatch.order.DeliveryStatus;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.resilience.annotation.Retryable;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Quotes, books, reads and cancels deliveries with a location's own DoorDash Drive account
 * (KAN-149). Every failure becomes a {@link DoorDashException} that says whether trying again can
 * help.
 *
 * <p>Only {@link #find} retries by itself (ADR 0014), since it changes nothing. Booking and
 * cancelling are retried by the background tasks that call them, which first look at what the last
 * try did.
 */
public class DoorDashDrive {

  private static final Logger LOG = LoggerFactory.getLogger(DoorDashDrive.class);

  private static final int LONGEST_DETAIL = 500;

  private final DoorDashClient client;
  private final DoorDashTokens tokens;

  /**
   * Creates the client.
   *
   * @param client calls DoorDash
   * @param tokens signs the calls
   */
  DoorDashDrive(DoorDashClient client, DoorDashTokens tokens) {
    this.client = client;
    this.tokens = tokens;
  }

  /**
   * Asks what a delivery would cost and whether DoorDash makes it. Books nothing; DoorDash holds
   * the price for five minutes.
   *
   * @param credentials the location's DoorDash account
   * @param job the delivery
   * @return the delivery with its fee
   * @throws DoorDashException when DoorDash refused or did not answer
   */
  public DeliveryReport quote(IntegrationCredentials credentials, DeliveryJob job) {
    return call(credentials, token -> client.quote(token, request(job)));
  }

  /**
   * Books a delivery.
   *
   * @param credentials the location's DoorDash account
   * @param job the delivery; its id makes a repeat a {@link Refusal#CONFLICT} instead of a second
   *     booking
   * @return the booked delivery
   * @throws DoorDashException when DoorDash refused or did not answer
   */
  public DeliveryReport create(IntegrationCredentials credentials, DeliveryJob job) {
    return call(credentials, token -> client.create(token, request(job)));
  }

  /**
   * Reads a delivery. Tried three times in all while DoorDash does not answer, waiting about one
   * then two seconds, as DoorDash suggests.
   *
   * @param credentials the location's DoorDash account
   * @param externalId the id it was booked with
   * @return the delivery, or empty when DoorDash has none with this id
   * @throws DoorDashException when DoorDash refused or did not answer
   */
  @Retryable(
      includes = DoorDashException.Unavailable.class,
      maxRetries = 2,
      delay = 1000,
      multiplier = 2,
      jitter = 250)
  public Optional<DeliveryReport> find(IntegrationCredentials credentials, String externalId) {
    try {
      return Optional.of(call(credentials, token -> client.get(token, externalId)));
    } catch (DoorDashException.Refused refused) {
      if (refused.refusal() == Refusal.UNKNOWN_DELIVERY) {
        return Optional.empty();
      }
      throw refused;
    }
  }

  /**
   * Cancels a delivery. DoorDash allows it only until a driver is assigned.
   *
   * @param credentials the location's DoorDash account
   * @param externalId the id it was booked with
   * @return the cancelled delivery
   * @throws DoorDashException with {@link Refusal#CONFLICT} when it is too late, or for any other
   *     refusal or outage
   */
  public DeliveryReport cancel(IntegrationCredentials credentials, String externalId) {
    return call(credentials, token -> client.cancel(token, externalId));
  }

  private DeliveryReport call(
      IntegrationCredentials credentials, Function<String, Delivery> request) {
    try {
      return delivery(request.apply(tokens.authorization(credentials)));
    } catch (RestClientResponseException answered) {
      throw problem(answered);
    } catch (ResourceAccessException unreachable) {
      LOG.warn("DoorDash could not be reached", unreachable);
      throw new DoorDashException.Unavailable("DoorDash could not be reached");
    } catch (RestClientException unreadable) {
      LOG.warn("DoorDash's answer could not be read", unreadable);
      throw new DoorDashException.Unavailable("DoorDash's answer could not be read");
    }
  }

  private static DoorDashException problem(RestClientResponseException answered) {
    HttpStatusCode status = answered.getStatusCode();
    if (status.is5xxServerError() || status.isSameCodeAs(HttpStatus.TOO_MANY_REQUESTS)) {
      return new DoorDashException.Unavailable("DoorDash answered %d".formatted(status.value()));
    }
    Refusal refusal =
        switch (HttpStatus.resolve(status.value())) {
          case UNAUTHORIZED, FORBIDDEN -> Refusal.CREDENTIALS;
          case NOT_FOUND -> Refusal.UNKNOWN_DELIVERY;
          case CONFLICT -> Refusal.CONFLICT;
          case UNPROCESSABLE_CONTENT -> Refusal.NOT_DELIVERABLE;
          case null, default -> Refusal.INVALID;
        };
    return new DoorDashException.Refused(refusal, detail(answered));
  }

  /** DoorDash's explanation, naming the wrong fields when it lists them. */
  private static String detail(RestClientResponseException answered) {
    Problem problem;
    try {
      problem = answered.getResponseBodyAs(Problem.class);
    } catch (RestClientException notDoorDashsForm) {
      return "";
    }
    if (problem == null) {
      return "";
    }
    String text =
        problem.fieldErrors().isEmpty()
            ? Objects.toString(problem.message(), "")
            : problem.fieldErrors().stream()
                .map(wrong -> "%s: %s".formatted(wrong.field(), wrong.error()))
                .collect(Collectors.joining("; "));
    return text.substring(0, Math.min(text.length(), LONGEST_DETAIL));
  }

  private static Request request(DeliveryJob job) {
    return new Request(
        job.externalId(),
        job.pickup().address(),
        job.pickup().name(),
        job.pickup().phone(),
        job.orderNumber(),
        job.dropoff().address(),
        job.dropoff().phone(),
        job.dropoff().name(),
        job.instructions().isEmpty() ? null : job.instructions(),
        job.orderValue().minorUnits(),
        job.tip().minorUnits(),
        job.readyAt().orElse(null),
        job.items().stream()
            .map(item -> new DoorDashClient.Item(item.name(), item.quantity()))
            .toList());
  }

  private static DeliveryReport delivery(Delivery answer) {
    return new DeliveryReport(
        status(answer.deliveryStatus()),
        amount(answer.fee()),
        amount(answer.tip()),
        Optional.ofNullable(answer.trackingUrl()),
        Optional.ofNullable(answer.supportReference()),
        Optional.ofNullable(answer.pickupTimeEstimated()),
        Optional.ofNullable(answer.dropoffTimeEstimated()),
        Optional.ofNullable(answer.cancellationReason()));
  }

  /**
   * No charge is negative, and one that can't be right must not keep a booking from being saved.
   */
  private static Optional<Long> amount(Long cents) {
    return Optional.ofNullable(cents).filter(known -> known >= 0);
  }

  /** DoorDash's status in Dishpatch's words; empty for a quote or a status added later. */
  private static Optional<DeliveryStatus> status(String name) {
    return switch (name) {
      case "created" -> Optional.of(DeliveryStatus.WAITING_FOR_DRIVER);
      case "confirmed", "enroute_to_pickup" -> Optional.of(DeliveryStatus.DRIVER_ASSIGNED);
      case "arrived_at_pickup" -> Optional.of(DeliveryStatus.DRIVER_AT_PICKUP);
      case "picked_up", "enroute_to_dropoff" -> Optional.of(DeliveryStatus.PICKED_UP);
      case "arrived_at_dropoff" -> Optional.of(DeliveryStatus.DRIVER_AT_DROPOFF);
      case "delivered" -> Optional.of(DeliveryStatus.DELIVERED);
      case "cancelled" -> Optional.of(DeliveryStatus.CANCELLED);
      case null, default -> Optional.empty();
    };
  }
}
