package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.OrderSource.ExternalOrder;
import dev.manish.dishpatch.order.application.OtherTillOrders;
import dev.manish.dishpatch.order.application.OtherTillOrders.ForPerson;
import dev.manish.dishpatch.order.application.OtherTillOrders.ForProgram;
import dev.manish.dishpatch.order.domain.OtherTillEntry.Answer;
import dev.manish.dishpatch.order.domain.OtherTillEntry.Report;
import dev.manish.dishpatch.order.domain.OtherTillEntry.State;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.shared.validation.PlainText;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Our orders on their way into a till that is not ours (KAN-439): what the program beside it still
 * has to put in, how each went, and those that wait for a person.
 */
@RestController
@RequestMapping("/api/v1/locations/{locationId}/other-till-orders")
public class OtherTillController {

  private final OtherTillOrders orders;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param orders how far each order came
   * @param managedLocations reads the locations each person works at
   */
  public OtherTillController(OtherTillOrders orders, ManagedLocations managedLocations) {
    this.orders = orders;
    this.managedLocations = managedLocations;
  }

  /**
   * The orders the program has to see to.
   *
   * @param locationId the program's location
   * @return the orders, the oldest first
   */
  @GetMapping
  @PreAuthorize("hasAnyRole('DEVICE_TILL', 'DEVICE_TILL_LINK')")
  @Operation(
      operationId = "listOtherTillOrders",
      summary = "List the orders that still have to go into the other till",
      description =
          "For the program beside a till that is not ours, which puts each order in and then"
              + " reports it. Accepted orders of the last hour come, at most 20 at a time; an older"
              + " one waits for a person and comes once they answer SEND. An order that is in"
              + " already comes again after it changed here. Orders that were brought from that"
              + " till, or by this program, don't come.")
  @ApiResponse(responseCode = "200", description = "OK")
  public OtherTillOrdersResponse listOtherTillOrders(@PathVariable UUID locationId) {
    return new OtherTillOrdersResponse(
        orders.forProgram(locationId).stream().map(OtherTillOrder::of).toList());
  }

  /**
   * Keeps what the program did with an order.
   *
   * @param locationId the program's location
   * @param orderId the order
   * @param request what it did
   * @return an empty 204
   */
  @PutMapping("/{orderId}")
  @PreAuthorize("hasAnyRole('DEVICE_TILL', 'DEVICE_TILL_LINK')")
  @Operation(
      operationId = "reportOtherTillOrder",
      summary = "Say how an order's way into the other till went",
      description =
          "The same report again changes nothing. FAILED, HELD and FOLLOW_UP put the order on the"
              + " list of those that wait for a person, with the reason.")
  @ApiResponse(responseCode = "204", description = "Noted")
  @ApiResponse(
      responseCode = "404",
      description = "The location has no such order",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> reportOtherTillOrder(
      @PathVariable UUID locationId,
      @PathVariable UUID orderId,
      @Valid @RequestBody OtherTillReportRequest request) {
    orders.report(
        locationId,
        orderId,
        new Report(
            request.state(),
            Optional.ofNullable(request.otherNumber()),
            Optional.ofNullable(request.reason()),
            request.orderVersion()));
    return ResponseEntity.noContent().build();
  }

  /**
   * The orders that wait for a person.
   *
   * @param locationId the location
   * @param accessToken the caller's token
   * @return the orders, the oldest first
   */
  @GetMapping("/needing-person")
  @PreAuthorize("hasAnyRole('STAFF', 'DEVICE_TILL', 'DEVICE_TILL_LINK')")
  @Operation(
      operationId = "listOtherTillOrdersNeedingPerson",
      summary = "List the orders that a person has to see to in the other till",
      description =
          "Those that the program could not put in, held back, or left something to do for, and"
              + " those that nobody put in within the hour. An order stays for three days or until"
              + " it is answered. Empty while no such program is paired.")
  @ApiResponse(responseCode = "200", description = "OK")
  public OrdersNeedingPersonResponse listOtherTillOrdersNeedingPerson(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    requireWorksAt(locationId, accessToken);
    return new OrdersNeedingPersonResponse(
        orders.forPerson(locationId).stream().map(OrderNeedingPerson::of).toList());
  }

  /**
   * Takes an order off that list.
   *
   * @param locationId the location
   * @param orderId the order
   * @param request what the person decided
   * @param accessToken the caller's token
   * @return an empty 204
   */
  @PostMapping("/{orderId}/answer")
  @PreAuthorize("hasAnyRole('STAFF', 'DEVICE_TILL', 'DEVICE_TILL_LINK')")
  @Operation(
      operationId = "answerOtherTillOrder",
      summary = "Send a waiting order into the other till, or say that it was rung in there",
      description =
          "SEND has the program put it in, whatever its age. RANG_IN means that a person did, or"
              + " did what was left to do there, and takes the order off the list for good.")
  @ApiResponse(responseCode = "204", description = "Noted")
  @ApiResponse(
      responseCode = "404",
      description = "The location has no such order",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "409",
      description = "STALE_VERSION: it went in meanwhile, or somebody answered otherwise",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> answerOtherTillOrder(
      @PathVariable UUID locationId,
      @PathVariable UUID orderId,
      @Valid @RequestBody OtherTillAnswerRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    requireWorksAt(locationId, accessToken);
    orders.answer(
        locationId,
        orderId,
        request.answer(),
        isDevice(accessToken) ? null : UUID.fromString(accessToken.getSubject()));
    return ResponseEntity.noContent().build();
  }

  /** A device's own location was checked with its token already. */
  private void requireWorksAt(UUID locationId, Jwt accessToken) {
    if (!isDevice(accessToken)) {
      StaffMember.signedIn(accessToken, managedLocations).requireWorksAt(locationId);
    }
  }

  private static boolean isDevice(Jwt accessToken) {
    return TokenAudience.DEVICE.isFor(accessToken);
  }

  /**
   * What the program did with an order.
   *
   * @param state how far it came
   * @param otherNumber its number in that till
   * @param reason why it did not go in, or what is left to do there
   * @param orderVersion the order's version as the program had read it
   */
  public record OtherTillReportRequest(
      @NotNull State state,
      @Schema(description = "Its number in the other till", example = "1057")
          @Size(min = 1, max = 40) @Pattern(regexp = PlainText.ONE_LINE) String otherNumber,
      @Schema(
              description = "Why it did not go in, or what is left to do there, for staff to read",
              example = "No dish there is called Lamb Momo")
          @Size(min = 1, max = 300) @Pattern(regexp = PlainText.ONE_LINE) String reason,
      @NotNull Long orderVersion) {}

  /**
   * What a person decided.
   *
   * @param answer send it, or it was rung in by hand
   */
  public record OtherTillAnswerRequest(@NotNull Answer answer) {}

  /**
   * What the program has to see to.
   *
   * @param orders the orders, the oldest first
   */
  public record OtherTillOrdersResponse(List<OtherTillOrder> orders) {}

  /**
   * An order for the program.
   *
   * @param orderVersion the version to report it with
   * @param state what the program said of it last
   * @param otherNumber its number in the other till, once it is in
   * @param checked whether a person looked at it and wants it sent
   * @param externalId its id where it was made; absent for an order made here
   * @param delivery whether a driver brings an order made elsewhere to the guest
   * @param order the order as it is now
   */
  public record OtherTillOrder(
      long orderVersion,
      @Schema(description = "What the program reported last; absent for a new order") State state,
      String otherNumber,
      @Schema(description = "A person looked at it and wants it sent, so don't hold it again")
          boolean checked,
      @Schema(
              description =
                  "Its id where it was made, which marks it in the other till; absent for an order"
                      + " made here")
          String externalId,
      @Schema(description = "Whether a driver brings an order that was made elsewhere")
          boolean delivery,
      OrderResponse order) {

    static OtherTillOrder of(ForProgram one) {
      Optional<ExternalOrder> there = one.order().order().source().external();
      return new OtherTillOrder(
          one.entry().version(),
          one.entry().state().orElse(null),
          one.entry().otherNumber().orElse(null),
          one.entry().checked(),
          there.map(ExternalOrder::id).orElse(null),
          there.filter(ExternalOrder::delivered).isPresent(),
          OrderResponse.of(one.order()));
    }
  }

  /**
   * The list for a person.
   *
   * @param orders the orders, the oldest first
   */
  public record OrdersNeedingPersonResponse(List<OrderNeedingPerson> orders) {}

  /**
   * An order that waits for a person.
   *
   * @param state what the program said of it
   * @param reason why it did not go in, or what is left to do
   * @param otherNumber its number in the other till
   * @param order the order
   */
  public record OrderNeedingPerson(
      @Schema(
              description =
                  "FAILED or HELD: it is not in the other till. FOLLOW_UP: it is, with something"
                      + " left to do there, so SEND is no answer. Absent: nothing was heard of it"
                      + " for an hour after it was placed")
          State state,
      String reason,
      String otherNumber,
      OrderSummaryResponse order) {

    static OrderNeedingPerson of(ForPerson one) {
      return new OrderNeedingPerson(
          one.entry().state().orElse(null),
          one.entry().reason().orElse(null),
          one.entry().otherNumber().orElse(null),
          OrderSummaryResponse.of(one.order()));
    }
  }
}
