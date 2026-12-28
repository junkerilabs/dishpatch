package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.api.ProfileController.ProfileChanges;
import dev.manish.dishpatch.identity.application.CustomerAccounts;
import dev.manish.dishpatch.identity.application.CustomerCare;
import dev.manish.dishpatch.identity.application.Profiles.Profile;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * An operator administrator looks after a customer's account from inside a restaurant (KAN-355).
 * The id is the {@code userId} of the customer list; someone who only ordered as a guest has none.
 */
@RestController
@RequestMapping("/api/v1/admin/customer-accounts/{userId}")
@PreAuthorize("hasRole('OPERATOR_ADMIN')")
public class CustomerCareController {

  private final CustomerCare care;
  private final CustomerAccounts accounts;

  /**
   * Creates the controller.
   *
   * @param care reads and corrects accounts
   * @param accounts deletes accounts
   */
  public CustomerCareController(CustomerCare care, CustomerAccounts accounts) {
    this.care = care;
    this.accounts = accounts;
  }

  /**
   * One customer's account, with the version a change needs.
   *
   * @param userId the customer
   * @return the account and its {@code ETag}
   */
  @GetMapping
  @Operation(
      operationId = "getCustomerAccount",
      summary = "Read a customer's account",
      description = "For operator administrators working inside the tenant.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"),
      content = @Content(schema = @Schema(implementation = CustomerAccountResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "No customer with an account here has that id",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<CustomerAccountResponse> getCustomerAccount(@PathVariable UUID userId) {
    return respond(care.get(userId));
  }

  /**
   * Corrects a customer's name or phone.
   *
   * @param userId the customer
   * @param ifMatch the {@code ETag} from the last read
   * @param changes the properties to change
   * @return the changed account, with its new {@code ETag}
   */
  @PatchMapping(consumes = ProfileController.MERGE_PATCH_JSON)
  @Operation(
      operationId = "updateCustomerAccount",
      summary = "Correct a customer's name or phone",
      description =
          "For operator administrators working inside the tenant. Customers change their email"
              + " themselves, with a link sent to the new address.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The new version"),
      content = @Content(schema = @Schema(implementation = CustomerAccountResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "No customer with an account here has that id",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "412",
      description = "The account changed since the If-Match version was read",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "428",
      description = "The If-Match header is missing",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<CustomerAccountResponse> updateCustomerAccount(
      @PathVariable UUID userId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody ProfileChanges changes) {
    return respond(care.update(userId, IfMatch.require(ifMatch), changes.toChanges()));
  }

  /**
   * Emails a customer a link to choose a new password.
   *
   * @param userId the customer
   * @return an empty 202
   */
  @PostMapping("/password-reset")
  @Operation(
      operationId = "sendCustomerPasswordReset",
      summary = "Email a customer a password reset link",
      description =
          "For operator administrators working inside the tenant. The link goes to the customer's"
              + " own address only; after too many in an hour nothing is sent.")
  @ApiResponse(responseCode = "202", description = "Accepted")
  @ApiResponse(
      responseCode = "404",
      description = "No customer with an account here has that id",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> sendCustomerPasswordReset(@PathVariable UUID userId) {
    care.sendPasswordReset(userId);
    return ResponseEntity.accepted().build();
  }

  /**
   * Deletes a customer's account for good, as the customer could themselves.
   *
   * @param userId the customer
   * @return an empty 204
   */
  @DeleteMapping
  @Operation(
      operationId = "deleteCustomerAccount",
      summary = "Delete a customer's account",
      description =
          "For operator administrators working inside the tenant, with a fresh authenticator code"
              + " and a reason. Takes effect at once and can't be undone. Orders and payments stay"
              + " without anything that says whose they were.")
  @ApiResponse(responseCode = "204", description = "No Content")
  @ApiResponse(
      responseCode = "403",
      description = "EMAIL_NOT_VERIFIED: the customer never confirmed their email address",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "404",
      description = "No customer with an account here has that id",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "409",
      description = "An order is still open or a booking is coming up",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> deleteCustomerAccount(@PathVariable UUID userId) {
    accounts.deleteForCustomer(userId);
    return ResponseEntity.noContent().build();
  }

  private static ResponseEntity<CustomerAccountResponse> respond(Profile account) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(account.version()).formattedTag())
        .body(
            new CustomerAccountResponse(
                account.id(),
                account.email(),
                account.emailVerified(),
                account.name(),
                account.phone()));
  }

  /**
   * A customer's account.
   *
   * @param id the account
   * @param email the sign-in email
   * @param emailVerified whether they confirmed it
   * @param name the name people read
   * @param phone the phone number in E.164 form, absent when they gave none
   */
  public record CustomerAccountResponse(
      UUID id,
      String email,
      boolean emailVerified,
      String name,
      @Schema(example = "+14155550100") String phone) {

    /** Leaves the contact details out of logs. */
    @Override
    public String toString() {
      return "CustomerAccountResponse[id=%s]".formatted(id);
    }
  }
}
