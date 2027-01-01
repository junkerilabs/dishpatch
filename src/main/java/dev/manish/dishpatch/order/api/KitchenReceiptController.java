package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.application.KitchenReceipts;
import dev.manish.dishpatch.order.application.KitchenReceipts.Receipt;
import dev.manish.dishpatch.order.domain.MissingInKitchen;
import dev.manish.dishpatch.shared.validation.PlainText;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Hears from the program that brings a location's orders to its kitchen (KAN-462). It calls with
 * its own token and nobody's PIN, so a changed PIN doesn't silence it.
 */
@RestController
@RequestMapping("/api/v1/locations/{locationId}/kitchen-receipts")
@PreAuthorize("hasRole('DEVICE_TILL')")
public class KitchenReceiptController {

  private final KitchenReceipts receipts;

  /**
   * Creates the controller.
   *
   * @param receipts keeps what the kitchen has
   */
  public KitchenReceiptController(KitchenReceipts receipts) {
    this.receipts = receipts;
  }

  /**
   * Notes that the program is running, and which orders are in the kitchen.
   *
   * @param locationId the program's location
   * @param request the orders
   * @param program the program's token
   * @return an empty 204
   */
  @PutMapping
  @Operation(
      operationId = "confirmKitchenReceipts",
      summary = "Say which orders are in the kitchen",
      description =
          "For the program that shows a location's orders to its kitchen, such as beside another"
              + " till. Call it every 15 seconds, with an empty list when nothing is new: tills"
              + " warn their staff when it falls silent, and about each order that it didn't"
              + " confirm. The same order again changes nothing. An order that is not at the"
              + " location, or that staff changed since it was read, is passed over.")
  @ApiResponse(responseCode = "204", description = "Noted")
  public ResponseEntity<Void> confirmKitchenReceipts(
      @PathVariable UUID locationId,
      @Valid @RequestBody KitchenReceiptsRequest request,
      @AuthenticationPrincipal Jwt program) {
    receipts.confirm(
        locationId,
        UUID.fromString(program.getSubject()),
        request.orders().stream()
            .map(one ->
                new Receipt(
                    one.orderId(),
                    Optional.ofNullable(one.changedAt()),
                    Optional.ofNullable(one.tillNumber())
                        .map(String::strip)
                        .filter(number -> !number.isEmpty())))
            .toList());
    return ResponseEntity.noContent().build();
  }

  /**
   * The orders that should be in the kitchen by now and were not confirmed.
   *
   * @param locationId the till's location
   * @return the orders, the oldest first
   */
  @GetMapping("/missing")
  @Operation(
      operationId = "listOrdersMissingInKitchen",
      summary = "List the orders that the kitchen's program did not confirm",
      description =
          "For a till that nobody is signed in at: the numbers of the orders that the kitchen"
              + " should have had for a minute, at most 50. Empty when no program brings orders to"
              + " the kitchen.")
  @ApiResponse(responseCode = "200", description = "OK")
  public MissingInKitchenResponse listOrdersMissingInKitchen(@PathVariable UUID locationId) {
    return new MissingInKitchenResponse(receipts.missing(locationId));
  }

  /**
   * Notes that the program no longer brings orders to the kitchen.
   *
   * @param locationId the program's location
   * @param program the program's token
   * @return an empty 204
   */
  @DeleteMapping
  @Operation(
      operationId = "stopKitchenReceipts",
      summary = "Say that the kitchen gets no more orders this way",
      description = "Tills stop warning. The next PUT starts it again, and unpairing ends it too.")
  @ApiResponse(responseCode = "204", description = "Noted")
  public ResponseEntity<Void> stopKitchenReceipts(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt program) {
    receipts.stop(UUID.fromString(program.getSubject()));
    return ResponseEntity.noContent().build();
  }

  /**
   * What the kitchen lacks.
   *
   * @param orders the orders, the oldest first
   */
  public record MissingInKitchenResponse(List<MissingInKitchen> orders) {}

  /**
   * What the kitchen has.
   *
   * @param orders the orders that are new there since the last call, or all of them
   */
  public record KitchenReceiptsRequest(
      @NotNull @Size(max = 100) List<@NotNull @Valid KitchenReceipt> orders) {}

  /**
   * An order that the kitchen has.
   *
   * @param orderId the order
   * @param changedAt the order's {@code changedAt} as the program read it
   * @param tillNumber the order's number in the program's till
   */
  public record KitchenReceipt(
      @NotNull UUID orderId,
      @Schema(
              description =
                  "The order's changedAt as it was read, or nothing when it had none. After a"
                      + " change by staff the kitchen has to get the order again")
          Instant changedAt,
      @Schema(
              description =
                  "The order's number in the program's till, which the kitchen's tickets show. Left"
                      + " out, it stays as it is")
          @Size(min = 1, max = 40) @Pattern(regexp = PlainText.ONE_LINE) String tillNumber) {}
}
