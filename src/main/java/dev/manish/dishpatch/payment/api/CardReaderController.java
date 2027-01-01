package dev.manish.dishpatch.payment.api;

import static dev.manish.dishpatch.shared.validation.PlainText.ONE_LINE;

import dev.manish.dishpatch.payment.application.CardReaders;
import dev.manish.dishpatch.payment.application.CardReaders.ListedReader;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The card readers at a location's counter (KAN-374). Staff pick one to take a payment; managers
 * and owners add and remove them, at a till or in the admin.
 */
@RestController
@RequestMapping("/api/v1/locations/{locationId}/card-readers")
public class CardReaderController {

  private final CardReaders readers;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param readers lists, adds and removes readers
   * @param managedLocations which locations each staff member works at
   */
  public CardReaderController(CardReaders readers, ManagedLocations managedLocations) {
    this.readers = readers;
    this.managedLocations = managedLocations;
  }

  /**
   * A location's readers.
   *
   * @param locationId the location
   * @param accessToken the staff member
   * @return the readers
   */
  @GetMapping
  @PreAuthorize("hasRole('STAFF')")
  @Operation(
      operationId = "listCardReaders",
      summary = "List a location's card readers",
      description =
          "The Stripe readers paired with the location, and whether each can take a payment now."
              + " Empty before the first one, and where no card payments are set up.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = CardReadersResponse.class)))
  public CardReadersResponse listCardReaders(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    return new CardReadersResponse(readers.list(locationId, staff(accessToken)));
  }

  /**
   * Pairs a reader.
   *
   * @param locationId the location
   * @param body the code on its screen and what staff call it
   * @param accessToken the manager or owner
   * @return the reader
   */
  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(
      operationId = "addCardReader",
      summary = "Pair a card reader with a location",
      description =
          "For managers and owners. The reader shows a code of three words in its settings. It then"
              + " charges cards into the location's own Stripe account.")
  @ApiResponse(
      responseCode = "201",
      description = "Paired",
      content = @Content(schema = @Schema(implementation = ListedReader.class)))
  @ApiResponse(
      responseCode = "422",
      description = "No reader shows this code, or card payments are not set up",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ListedReader addCardReader(
      @PathVariable UUID locationId,
      @Valid @RequestBody CardReaderRequest body,
      @AuthenticationPrincipal Jwt accessToken) {
    return readers.register(
        locationId, body.code().strip(), body.label().strip(), staff(accessToken));
  }

  /**
   * Takes a reader away.
   *
   * @param locationId the location
   * @param readerId the reader
   * @param accessToken the manager or owner
   */
  @DeleteMapping("/{readerId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(
      operationId = "removeCardReader",
      summary = "Take a card reader away from a location",
      description =
          "For managers and owners. It takes no more payments until somebody pairs it again.")
  @ApiResponse(responseCode = "204", description = "Removed")
  @ApiResponse(
      responseCode = "409",
      description = "It is asking a guest for their card",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public void removeCardReader(
      @PathVariable UUID locationId,
      @PathVariable String readerId,
      @AuthenticationPrincipal Jwt accessToken) {
    readers.remove(locationId, readerId, staff(accessToken));
  }

  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  /**
   * A location's readers.
   *
   * @param readers them, in the order Stripe lists them
   */
  public record CardReadersResponse(List<ListedReader> readers) {}

  /**
   * A reader to pair.
   *
   * @param code the code on its screen, such as three words with hyphens
   * @param label what staff call it, such as {@code Front counter}
   */
  public record CardReaderRequest(
      @NotBlank @Size(max = 100) @Pattern(regexp = "[A-Za-z0-9 -]*") String code,
      @NotBlank @Size(max = 40) @Pattern(regexp = ONE_LINE) String label) {}
}
