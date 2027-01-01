package dev.manish.dishpatch.order.api;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.order.api.OrderResponse.OrderItem;
import dev.manish.dishpatch.order.application.Customers;
import dev.manish.dishpatch.order.application.Customers.TillHistory;
import dev.manish.dishpatch.order.domain.OrderingCustomer.LastAddress;
import dev.manish.dishpatch.order.domain.TillCustomer;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.Money;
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
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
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
    requireWorksAt(locationId, accessToken);
    List<TillCustomer> found = customers.atTill(locationId, request.search(), MAX_FOUND + 1);
    return new CustomerSearchResponse(
        found.stream().limit(MAX_FOUND).map(FoundCustomer::of).toList(), found.size() > MAX_FOUND);
  }

  /**
   * What a found customer had before, to put it on the till again.
   *
   * @param locationId the till's location
   * @param customerId the id a search gave
   * @param accessToken the staff member at the till
   * @return their latest orders here, and where the latest delivery went
   */
  @GetMapping("/api/v1/locations/{locationId}/customers/{customerId}/orders")
  @PreAuthorize("hasRole('STAFF') and principal.hasClaim('device')")
  @Operation(
      operationId = "getCustomerOrdersAtTill",
      summary = "Show what a found customer ordered before at the location",
      description =
          "For a customer that a search at the till found. At most their five latest orders at"
              + " this location, without cancelled ones, and no contact details.")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "The caller works at no such location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "CUSTOMER_NOT_FOUND: nobody who ordered there has that id",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public TillCustomerOrdersResponse getCustomerOrdersAtTill(
      @PathVariable UUID locationId,
      @PathVariable UUID customerId,
      @AuthenticationPrincipal Jwt accessToken) {
    requireWorksAt(locationId, accessToken);
    return TillCustomerOrdersResponse.of(customers.historyAt(locationId, customerId));
  }

  private void requireWorksAt(UUID locationId, Jwt accessToken) {
    if (!StaffMember.signedIn(accessToken, managedLocations).worksAt(locationId)) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such location");
    }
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

  /**
   * What a customer had before.
   *
   * @param lastAddress where their latest delivery went; absent when nothing was delivered
   * @param orders their latest orders, newest first
   */
  public record TillCustomerOrdersResponse(
      @Schema(description = "Where their latest delivery went; absent when nothing was delivered")
          TillCustomerAddress lastAddress,
      List<TillCustomerOrder> orders) {

    static TillCustomerOrdersResponse of(TillHistory history) {
      return new TillCustomerOrdersResponse(
          history.lastAddress().map(TillCustomerAddress::of).orElse(null),
          history.orders().stream().map(TillCustomerOrder::of).toList());
    }

    /** Leaves the address out of logs. */
    @Override
    public String toString() {
      return "TillCustomerOrdersResponse[]";
    }
  }

  /**
   * Where a delivery went.
   *
   * @param line1 the street address
   * @param line2 the apartment or suite; absent for none
   * @param city the city
   * @param region the state or region
   * @param postalCode the postal code
   * @param countryCode the ISO 3166 country code
   */
  public record TillCustomerAddress(
      String line1,
      String line2,
      String city,
      String region,
      String postalCode,
      String countryCode) {

    static TillCustomerAddress of(LastAddress address) {
      return new TillCustomerAddress(
          address.line1(),
          address.line2(),
          address.city(),
          address.region(),
          address.postalCode(),
          address.countryCode());
    }
  }

  /**
   * An order the customer had.
   *
   * @param id the order
   * @param orderNumber the number staff and the customer see
   * @param placedAt when it was placed
   * @param fulfillment pickup, delivery or for here
   * @param lines what was ordered, at the prices then
   * @param total what it came to
   * @param currency the ISO 4217 code of the amounts
   */
  public record TillCustomerOrder(
      UUID id,
      String orderNumber,
      Instant placedAt,
      Fulfillment fulfillment,
      @Schema(description = "What was ordered. Its ids fill a new order, at today's prices")
          List<OrderItem> lines,
      BigDecimal total,
      String currency) {

    static TillCustomerOrder of(OrderView order) {
      Money total = order.totals().total();
      return new TillCustomerOrder(
          order.id(),
          order.orderNumber(),
          order.placedAt(),
          order.fulfillment(),
          order.lines().stream().map(OrderItem::withoutStaff).toList(),
          total.amount(),
          total.currency().getCurrencyCode());
    }
  }
}
