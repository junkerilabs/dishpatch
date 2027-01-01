package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.application.ExternalOrders;
import dev.manish.dishpatch.order.application.ExternalOrders.Kept;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.DeviceKind;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Takes in the orders that a restaurant gets somewhere else (KAN-436), from the paired programs
 * that read them there. A device's token opens it only at its own location.
 */
@RestController
@PreAuthorize("hasAnyRole('DEVICE_TILL', 'DEVICE_TILL_LINK', 'DEVICE_ORDER_READER')")
public class ExternalOrderController {

  private static final SimpleGrantedAuthority ORDER_READER =
      new SimpleGrantedAuthority("ROLE_" + DeviceKind.ORDER_READER.role());

  private final ExternalOrders orders;

  /**
   * Creates the controller.
   *
   * @param orders keeps the copies
   */
  public ExternalOrderController(ExternalOrders orders) {
    this.orders = orders;
  }

  /**
   * Makes the copy of an order what the order is now.
   *
   * @param locationId the program's location
   * @param channel where the order was made
   * @param externalId its id there
   * @param request the order
   * @param program the calling program
   * @return the copy: 201 the first time, then 200, and nothing for an order that was cancelled
   *     before it came
   */
  @PutMapping("/api/v1/locations/{locationId}/external-orders/{channel}/{externalId}")
  @Operation(
      operationId = "keepExternalOrder",
      summary = "Send an order that was made somewhere else",
      description =
          "Send the whole order whenever it changes there, with a higher revision. It is accepted"
              + " and goes to the kitchen at once, at the prices given, and is never charged or"
              + " refunded here. The same id never makes a second order, so an answer that got lost"
              + " is asked for by sending the order again. Later changes show the kitchen what is"
              + " different; a cancelled order is cancelled here unless it was handed over. Opening"
              + " hours, sold-out items and dishes that are not on the menu don't stop an order.")
  @ApiResponse(responseCode = "200", description = "The copy was there already")
  @ApiResponse(responseCode = "201", description = "Placed")
  @ApiResponse(
      responseCode = "204",
      description = "It was cancelled before it ever came, so there is no copy",
      content = @Content)
  @ApiResponse(
      responseCode = "409",
      description =
          "STALE_VERSION: somebody changed it at the same moment; send it again."
              + " EXTERNAL_ID_REUSED: an order made more than a day earlier or later has this id."
              + " EMAIL_SOURCE_NOT_LIVE: a new order from an email program, of a place that the"
              + " restaurant has not set live",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<ExternalOrderResponse> keepExternalOrder(
      @PathVariable UUID locationId,
      @Parameter(
              description =
                  "Where it was made: DOORDASH, GRUBHUB, OTHER_WEBSITE, or OTHER_TILL from the"
                      + " program beside that till")
          @PathVariable
          OrderChannel channel,
      @Parameter(description = "Its id there, which never changes")
          @PathVariable
          @Pattern(regexp = "[A-Za-z0-9._:-]{1,100}") String externalId,
      @Valid @RequestBody ExternalOrderRequest request,
      Authentication program) {
    requireSends(channel, program);
    UUID programId = UUID.fromString(program.getName());
    return orders
        .keep(locationId, channel, request.toSentOrder(externalId), programId, isReader(program))
        .map(kept ->
            ResponseEntity.status(kept.isNew() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(ExternalOrderResponse.of(kept)))
        .orElseGet(() -> ResponseEntity.noContent().build());
  }

  /**
   * The program beside a till reads its orders and emails, paired as a till or as a link; one that
   * reads emails only those.
   */
  private static void requireSends(OrderChannel channel, Authentication program) {
    if (!channel.isExternal() || (channel == OrderChannel.OTHER_TILL && isReader(program))) {
      throw new DomainException(
          PlatformErrorCode.VALIDATION_FAILED,
          "This program sends no %s orders".formatted(channel));
    }
  }

  private static boolean isReader(Authentication program) {
    return program.getAuthorities().contains(ORDER_READER);
  }

  /**
   * The copy of an order.
   *
   * @param orderId its id here
   * @param orderNumber its number here
   * @param status where it stands here
   */
  public record ExternalOrderResponse(UUID orderId, String orderNumber, OrderStatus status) {

    static ExternalOrderResponse of(Kept kept) {
      return new ExternalOrderResponse(kept.orderId(), kept.orderNumber(), kept.status());
    }
  }
}
