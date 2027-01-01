package dev.manish.dishpatch.order.api;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.manish.dishpatch.order.application.Customers;
import dev.manish.dishpatch.order.domain.TillCustomer;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.MaskedContact;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Finds a customer of the location at a paired till, to put on the order staff take for them. It
 * shows a cashier enough to tell people apart and no more: a few names at a time, with the phone
 * number and email masked, and never the whole list. The admin's customer pages stay with managers
 * and owners ({@link CustomerController}).
 */
@RestController
public class TillCustomerController {

  /** Few enough to fit a till's screen; someone looking for one person types more letters. */
  private static final int MAX_FOUND = 8;

  private static final int MIN_TYPED = 3;

  private final Customers customers;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param customers finds customers
   * @param managedLocations which locations each staff member works at
   */
  public TillCustomerController(Customers customers, ManagedLocations managedLocations) {
    this.customers = customers;
    this.managedLocations = managedLocations;
  }

  /**
   * Finds customers. What was typed is in the body, so no name or number ends up in an address.
   *
   * @param locationId the till's location
   * @param request what was typed
   * @param accessToken the staff member at the till
   * @return the customers, the latest to order first
   */
  @PostMapping("/api/v1/locations/{locationId}/customer-searches")
  @PreAuthorize("hasRole('STAFF') and principal.hasClaim('device')")
  @Operation(
      operationId = "searchCustomersAtTill",
      summary = "Find a customer of the location at the till",
      description =
          "Finds part of a name, a whole phone number or its last four digits, or a whole email,"
              + " among people who ordered at the location and left an email or a phone number. At"
              + " most 8, the latest to order first, with no next page.")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "The caller works at no such location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public CustomerSearchResponse searchCustomersAtTill(
      @PathVariable UUID locationId,
      @Valid @RequestBody CustomerSearchRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    if (!StaffMember.signedIn(accessToken, managedLocations).worksAt(locationId)) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such location");
    }
    List<TillCustomer> found = customers.atTill(locationId, request.search(), MAX_FOUND + 1);
    return new CustomerSearchResponse(
        found.stream().limit(MAX_FOUND).map(FoundCustomer::of).toList(), found.size() > MAX_FOUND);
  }

  /**
   * What staff typed to find a customer.
   *
   * @param search part of a name, a whole phone number or its last four digits, or a whole email
   */
  public record CustomerSearchRequest(
      @Schema(
              example = "sara",
              description =
                  "Part of a name, a whole phone number or its last four digits, or a whole email;"
                      + " at least three letters or digits")
          @NotNull @Size(max = 100) String search) {

    /** Fewer would list everyone, a few letters at a time. */
    @JsonIgnore
    @AssertTrue(
        message = "type at least three letters or digits of a name, a phone number or an email")
    public boolean isLongEnough() {
      return search == null
          || search.codePoints().filter(Character::isLetterOrDigit).count() >= MIN_TYPED;
    }

    /** Leaves out what was typed, which may be somebody's contact details. */
    @Override
    public String toString() {
      return "CustomerSearchRequest[]";
    }
  }

  /**
   * The customers a search found.
   *
   * @param customers at most eight, the latest to order first
   * @param more whether there are others, whom more letters would find
   */
  public record CustomerSearchResponse(List<FoundCustomer> customers, boolean more) {}

  /**
   * A customer, as a cashier sees them.
   *
   * @param id stands for them when staff take their order; not an account id
   * @param name their name; absent when they never gave one
   * @param phone their phone number, all but the last four digits hidden; absent for none
   * @param email their email, mostly hidden; absent for none
   * @param lastOrderAt when they last ordered here
   */
  @Schema(name = "TillCustomerResponse")
  public record FoundCustomer(
      UUID id, String name, String phone, String email, Instant lastOrderAt) {

    static FoundCustomer of(TillCustomer customer) {
      return new FoundCustomer(
          customer.id(),
          customer.name().orElse(null),
          customer.phone().map(MaskedContact::phone).orElse(null),
          customer.email().map(MaskedContact::email).orElse(null),
          customer.lastOrderAt());
    }

    /** Leaves the contact details out of logs. */
    @Override
    public String toString() {
      return "FoundCustomer[id=%s]".formatted(id);
    }
  }
}
