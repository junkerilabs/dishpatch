package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.application.PublicLocations;
import dev.manish.dishpatch.location.application.PublicLocations.OrderTimes;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Lists the later times a guest can order for (KAN-298), open to anyone. The answer moves with the
 * clock, so it is never cached.
 */
@RestController
@PermitAll
public class OrderTimesController {

  private final PublicLocations locations;

  /**
   * Creates the controller.
   *
   * @param locations the public location reads
   */
  public OrderTimesController(PublicLocations locations) {
    this.locations = locations;
  }

  /**
   * The times on one date that a new order can ask for.
   *
   * @param locationId the location
   * @param fulfillment pickup or delivery, which decides the preparation time
   * @param date the date in the location's time zone; the first one with a time when left out
   * @param catering true for the times of a catering order (KAN-304)
   * @return the times
   */
  @GetMapping("/api/v1/locations/{locationId}/order-times")
  @Operation(
      operationId = "listOrderTimes",
      summary = "List the times a scheduled or catering order can be placed for on one date")
  @ApiResponse(
      responseCode = "200",
      description =
          "OK; no times when the location takes no scheduled orders that day, or no catering orders"
              + " when those are asked for")
  @ApiResponse(
      responseCode = "400",
      description = "The fulfillment or date is missing or malformed",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "404",
      description = "No such location, or it is archived",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public OrderTimesResponse list(
      @PathVariable UUID locationId,
      @RequestParam Fulfillment fulfillment,
      @RequestParam(required = false) LocalDate date,
      @Parameter(description = "True for the times of a catering order")
          @RequestParam(defaultValue = "false")
          boolean catering) {
    return OrderTimesResponse.of(
        catering
            ? locations.cateringTimes(locationId, fulfillment, date)
            : locations.orderTimes(locationId, fulfillment, date));
  }

  /**
   * The times on one date.
   *
   * @param timeZone the location's IANA time zone, which the dates are in
   * @param date the date
   * @param lastDate the last date that can be asked for
   * @param times the times, in order; send one of them as the order's {@code requestedTime}
   */
  @Schema(name = "OrderTimes")
  public record OrderTimesResponse(
      @Schema(example = "America/New_York") String timeZone,
      LocalDate date,
      LocalDate lastDate,
      List<Instant> times) {

    static OrderTimesResponse of(OrderTimes times) {
      return new OrderTimesResponse(
          times.timeZone().getId(), times.date(), times.lastDate(), times.times());
    }
  }
}
