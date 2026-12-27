package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.application.CustomerAccounts;
import dev.manish.dishpatch.identity.application.CustomerAccounts.Export;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * A signed-in customer's copy of their data and the deletion of their account (KAN-69). Only a
 * customer who confirmed their email gets in: the export includes what was ordered as a guest with
 * that address, which must not reach someone who only signed up with it.
 */
@RestController
@RequestMapping("/api/v1/me")
@PreAuthorize("hasRole('CUSTOMER')")
public class CustomerAccountController {

  private final CustomerAccounts accounts;

  /**
   * Creates the controller.
   *
   * @param accounts exports and deletes accounts
   */
  public CustomerAccountController(CustomerAccounts accounts) {
    this.accounts = accounts;
  }

  /**
   * Downloads everything the restaurant holds about the customer.
   *
   * @param accessToken the caller's access token, whose subject is the user id
   * @return the data, as a JSON file
   */
  @GetMapping("/export")
  @Operation(
      summary = "Download the signed-in customer's data",
      description =
          "One section per kind of record, such as account, addresses and orders. Orders, bookings"
              + " and messages made as a guest with the account's email are included.")
  @ApiResponse(responseCode = "200", description = "OK")
  @RateLimitedResponse
  public ResponseEntity<AccountExportResponse> exportAccount(
      @AuthenticationPrincipal Jwt accessToken) {
    Export export = accounts.export(userId(accessToken));
    return ResponseEntity.ok()
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.attachment().filename("my-data.json").build().toString())
        .contentType(MediaType.APPLICATION_JSON)
        .body(new AccountExportResponse(export.exportedAt(), export.sections()));
  }

  /**
   * Deletes the customer's account for good and signs them out. Orders and payments stay in the
   * restaurant's accounts without anything that says whose they were.
   *
   * @param accessToken the caller's access token, whose subject is the user id
   * @param request the current password
   * @return an empty 204 that clears the refresh cookie
   */
  @PostMapping("/deletion")
  @Operation(
      summary = "Delete the signed-in customer's account",
      description =
          "Takes effect at once and can't be undone. Refused while an order is open or a table is"
              + " booked.")
  @ApiResponse(responseCode = "204", description = "No Content")
  @ApiResponse(
      responseCode = "409",
      description = "An order is still open or a booking is coming up",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The current password is wrong, or the account also has a staff role",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public ResponseEntity<Void> deleteAccount(
      @AuthenticationPrincipal Jwt accessToken, @Valid @RequestBody DeleteAccountRequest request) {
    accounts.delete(userId(accessToken), request.currentPassword());
    return SignInController.signedOut();
  }

  private static UUID userId(Jwt accessToken) {
    return UUID.fromString(accessToken.getSubject());
  }

  /**
   * A request to delete the account.
   *
   * @param currentPassword the password the customer signs in with now
   */
  public record DeleteAccountRequest(@NotBlank @Size(max = 1000) String currentPassword) {

    @Override
    public String toString() {
      return "DeleteAccountRequest[]";
    }
  }

  /**
   * A customer's data.
   *
   * @param exportedAt when it was read
   * @param sections the records by kind, each a list
   */
  public record AccountExportResponse(Instant exportedAt, Map<String, List<?>> sections) {}
}
