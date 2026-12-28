package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.loyalty.LoyaltyMembers.Standing;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.application.Customers;
import dev.manish.dishpatch.order.application.Customers.Customer;
import dev.manish.dishpatch.order.application.Customers.CustomerDetail;
import dev.manish.dishpatch.order.application.Customers.CustomerFilter;
import dev.manish.dishpatch.order.application.Customers.CustomerPage;
import dev.manish.dishpatch.order.application.Customers.CustomerSort;
import dev.manish.dishpatch.order.application.Customers.Segment;
import dev.manish.dishpatch.order.domain.OrderingCustomer;
import dev.manish.dishpatch.order.domain.OrderingCustomer.Favorite;
import dev.manish.dishpatch.order.domain.OrderingCustomer.LastAddress;
import dev.manish.dishpatch.order.domain.OrderingCustomer.RecentOrder;
import dev.manish.dishpatch.order.domain.OrderingCustomer.SegmentCounts;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.CsvExport;
import dev.manish.dishpatch.shared.web.MaskedContact;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * The people who order at the restaurant (KAN-318). Owners see everyone with full contact details
 * and may export them. Managers see those who ordered at their locations, with the email and phone
 * masked and no address, as on the loyalty member list (KAN-262).
 *
 * <p>A customer is named in links by the id of their first order there, so that no email address
 * ends up in a URL or an access log.
 */
@RestController
@RequestMapping("/api/v1/admin/customers")
public class CustomerController {

  private static final int MAX_SIZE = 100;
  private static final int MAX_PAGE = 100_000;
  private static final String DEFAULT_SIZE = "25";

  private static final List<String> COLUMNS =
      List.of(
          "Name",
          "Email",
          "Phone",
          "Account",
          "Orders",
          "Spent",
          "First order",
          "Last order",
          "Points",
          "Tier");

  private final Customers customers;
  private final ManagedLocations managedLocations;
  private final Clock clock;

  /**
   * Creates the controller.
   *
   * @param customers reads the customers
   * @param managedLocations the locations a manager manages
   * @param clock the date in an export's file name
   */
  public CustomerController(Customers customers, ManagedLocations managedLocations, Clock clock) {
    this.customers = customers;
    this.managedLocations = managedLocations;
    this.clock = clock;
  }

  /**
   * One page of customers, with how many each filter has.
   *
   * @param query which customers, and in what order
   * @param page the page, from 0
   * @param size the most customers on it
   * @param accessToken the signed-in owner or manager
   * @return the page
   */
  @GetMapping
  @PreAuthorize("hasAnyRole('MANAGER', 'OWNER')")
  @Operation(
      operationId = "listCustomers",
      summary = "Page the people who ordered, with their orders and spend",
      description =
          "Someone who ordered as a guest and later opened an account with the same email is one"
              + " customer. Cancelled and unpaid orders do not count, and refunds are taken off."
              + " Managers and platform operators get masked emails and phone numbers.")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "400",
      description = "A filter, page or size is not valid",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public CustomerPageResponse listCustomers(
      @Valid @ParameterObject CustomerQuery query,
      @Parameter(description = "The page, from 0")
          @RequestParam(defaultValue = "0")
          @Min(0) @Max(MAX_PAGE) int page,
      @Parameter(description = "The most customers on the page")
          @RequestParam(defaultValue = DEFAULT_SIZE)
          @Min(1) @Max(MAX_SIZE) int size,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    return CustomerPageResponse.of(
        customers.page(staff, query.filter(), page, size), page, size, staff.listsContacts());
  }

  /**
   * Exports the customers as CSV, for an owner.
   *
   * @param query which customers, and in what order
   * @param accessToken the signed-in owner
   * @return the file
   */
  @GetMapping("/export")
  @PreAuthorize("hasRole('OWNER')")
  @Operation(operationId = "exportCustomers", summary = "Export the customers as CSV")
  @ApiResponse(
      responseCode = "200",
      description = "At most 50,000 rows, in the order asked for",
      content = @Content(mediaType = CsvExport.TEXT_CSV, schema = @Schema(type = "string")))
  @ApiResponse(
      responseCode = "400",
      description = "A filter is not valid",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<StreamingResponseBody> exportCustomers(
      @Valid @ParameterObject CustomerQuery query, @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    CustomerFilter filter = query.filter();
    customers.beginExport(staff, filter);
    return CsvExport.response(
        "customers-%s.csv".formatted(LocalDate.now(clock.withZone(ZoneOffset.UTC))),
        Customers.EXPORT_ROWS,
        COLUMNS,
        table ->
            customers.each(
                staff,
                filter,
                customer -> {
                  OrderingCustomer row = customer.row();
                  table.add(
                      row.name(),
                      row.email(),
                      row.phone().orElse(null),
                      row.userId().isPresent() ? "Yes" : "No",
                      row.orders(),
                      row.spent(),
                      row.firstOrderAt(),
                      row.lastOrderAt(),
                      customer.standing().map(Standing::points).orElse(null),
                      customer.standing().flatMap(Standing::tier).orElse(null));
                }));
  }

  /**
   * One customer, with what they order most and their latest orders.
   *
   * @param customerId the id from the list
   * @param accessToken the signed-in owner or manager
   * @return the customer
   */
  @GetMapping("/{customerId}")
  @PreAuthorize("hasAnyRole('MANAGER', 'OWNER')")
  @Operation(
      operationId = "getCustomer",
      summary = "Read one customer with their favorites and latest orders")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "No customer at the caller's locations has that id",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public CustomerDetailResponse getCustomer(
      @PathVariable UUID customerId, @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    return CustomerDetailResponse.of(customers.get(staff, customerId), staff.everyLocation());
  }

  /**
   * The filters and order the list and its export share.
   *
   * @param segment the kind of customer; everyone when left out
   * @param search part of a name, email or phone number; for a manager only a whole email or number
   * @param locationId only orders at this location
   * @param sort the order; latest order first when left out
   */
  public record CustomerQuery(
      @Parameter(
              description =
                  "NEW_THIS_MONTH: first order this calendar month. REGULARS: at least 3 orders in"
                      + " the last six months. NOT_SEEN_LATELY: last order over 60 days ago."
                      + " MEMBERS: in the rewards program")
          @Schema(defaultValue = "ALL")
          Segment segment,
      @Parameter(
              description =
                  "Part of a name, email or phone. For a manager or a platform operator, who sees"
                      + " emails and phone numbers masked, only a whole email or a phone number of"
                      + " at least 10 digits matches.")
          @Size(max = 100) String search,
      @Parameter(description = "Only orders at this location") UUID locationId,
      @Parameter(description = "Latest, highest or most first") @Schema(defaultValue = "LAST_ORDER")
          CustomerSort sort) {

    CustomerFilter filter() {
      return new CustomerFilter(
          Objects.requireNonNullElse(segment, Segment.ALL),
          Optional.ofNullable(search),
          Optional.ofNullable(locationId),
          Objects.requireNonNullElse(sort, CustomerSort.LAST_ORDER));
    }
  }

  /**
   * One page of customers.
   *
   * @param currency the currency of what they spent, the one most orders use; left out when there
   *     are no orders yet
   * @param customers the customers
   * @param counts how many customers each filter has among those the search finds
   * @param page the page, from 0
   * @param size the most customers on a page
   */
  public record CustomerPageResponse(
      String currency,
      List<CustomerResponse> customers,
      CustomerCountsResponse counts,
      int page,
      int size) {

    static CustomerPageResponse of(CustomerPage found, int page, int size, boolean owner) {
      return new CustomerPageResponse(
          found.currency().orElse(null),
          found.customers().stream().map(customer -> CustomerResponse.of(customer, owner)).toList(),
          CustomerCountsResponse.of(found.counts()),
          page,
          size);
    }
  }

  /**
   * How many customers each filter has.
   *
   * @param all everyone
   * @param newThisMonth those whose first order was this calendar month
   * @param regulars those with at least three orders in the last six months
   * @param notSeenLately those whose last order was over 60 days ago
   * @param members those in the rewards program
   */
  public record CustomerCountsResponse(
      long all, long newThisMonth, long regulars, long notSeenLately, long members) {

    static CustomerCountsResponse of(SegmentCounts counts) {
      return new CustomerCountsResponse(
          counts.all(),
          counts.newThisMonth(),
          counts.regulars(),
          counts.notSeenLately(),
          counts.members());
    }
  }

  /**
   * A customer.
   *
   * @param id stands for them in this API; not an account id
   * @param userId their account; left out when they only ordered as a guest
   * @param name their name
   * @param email their email, masked for managers
   * @param phone the phone number on their latest guest order, masked for managers; left out when
   *     they never gave one
   * @param orders how many orders count: not cancelled, and paid if paid by card
   * @param spent what those came to, less refunds
   * @param firstOrderAt when they first ordered
   * @param lastOrderAt when they last ordered
   * @param loyalty their points and tier; left out when they are not in the loyalty program
   */
  public record CustomerResponse(
      UUID id,
      UUID userId,
      String name,
      String email,
      String phone,
      int orders,
      BigDecimal spent,
      Instant firstOrderAt,
      Instant lastOrderAt,
      CustomerLoyaltyResponse loyalty) {

    static CustomerResponse of(Customer customer, boolean owner) {
      OrderingCustomer row = customer.row();
      return new CustomerResponse(
          row.id(),
          row.userId().orElse(null),
          row.name(),
          owner ? row.email() : MaskedContact.email(row.email()),
          row.phone().map(phone -> owner ? phone : MaskedContact.phone(phone)).orElse(null),
          row.orders(),
          row.spent(),
          row.firstOrderAt(),
          row.lastOrderAt(),
          customer.standing().map(CustomerLoyaltyResponse::of).orElse(null));
    }

    /** Leaves the contact details out of logs. */
    @Override
    public String toString() {
      return "CustomerResponse[id=%s]".formatted(id);
    }
  }

  /**
   * A customer's place in the loyalty program.
   *
   * @param points the points they can spend
   * @param tier their tier; left out while they have none
   */
  public record CustomerLoyaltyResponse(int points, String tier) {

    static CustomerLoyaltyResponse of(Standing standing) {
      return new CustomerLoyaltyResponse(standing.points(), standing.tier().orElse(null));
    }
  }

  /**
   * One customer in full.
   *
   * @param customer the customer
   * @param currency the currency of what they spent
   * @param averageOrder what they spent for each order
   * @param address where their latest delivery went; left out for managers, and without a delivery
   * @param favorites up to five items they order most
   * @param recentOrders their ten latest orders, cancelled ones too
   */
  public record CustomerDetailResponse(
      CustomerResponse customer,
      String currency,
      BigDecimal averageOrder,
      CustomerAddressResponse address,
      List<CustomerFavoriteResponse> favorites,
      List<CustomerOrderResponse> recentOrders) {

    static CustomerDetailResponse of(CustomerDetail detail, boolean owner) {
      return new CustomerDetailResponse(
          CustomerResponse.of(detail.customer(), owner),
          detail.currency(),
          detail.averageOrder(),
          detail
              .lastAddress()
              .filter(address -> owner)
              .map(CustomerAddressResponse::of)
              .orElse(null),
          detail.favorites().stream().map(CustomerFavoriteResponse::of).toList(),
          detail.recentOrders().stream().map(CustomerOrderResponse::of).toList());
    }
  }

  /**
   * Where a delivery went.
   *
   * @param line1 the street
   * @param line2 the apartment or the like; left out for none
   * @param city the city
   * @param region the state
   * @param postalCode the ZIP code
   * @param countryCode the two-letter country code
   */
  public record CustomerAddressResponse(
      String line1,
      String line2,
      String city,
      String region,
      String postalCode,
      String countryCode) {

    static CustomerAddressResponse of(LastAddress address) {
      return new CustomerAddressResponse(
          address.line1(),
          address.line2(),
          address.city(),
          address.region(),
          address.postalCode(),
          address.countryCode());
    }

    /** Leaves the address out of logs. */
    @Override
    public String toString() {
      return "CustomerAddressResponse[]";
    }
  }

  /**
   * An item a customer orders.
   *
   * @param menuItemId the item
   * @param name its name on their orders
   * @param ordered how many they ordered
   */
  public record CustomerFavoriteResponse(UUID menuItemId, String name, int ordered) {

    static CustomerFavoriteResponse of(Favorite favorite) {
      return new CustomerFavoriteResponse(
          favorite.menuItemId(), favorite.name(), favorite.ordered());
    }
  }

  /**
   * One of a customer's orders.
   *
   * @param id the order
   * @param orderNumber its number
   * @param locationId its location
   * @param status where it stands
   * @param fulfillment pickup or delivery
   * @param placedAt when it was placed
   * @param total what it came to
   * @param refunded what was given back
   * @param currency the currency of the amounts
   */
  public record CustomerOrderResponse(
      UUID id,
      String orderNumber,
      UUID locationId,
      OrderStatus status,
      Fulfillment fulfillment,
      Instant placedAt,
      BigDecimal total,
      BigDecimal refunded,
      String currency) {

    static CustomerOrderResponse of(RecentOrder order) {
      return new CustomerOrderResponse(
          order.id(),
          order.orderNumber(),
          order.locationId(),
          order.status(),
          order.fulfillment(),
          order.placedAt(),
          order.total(),
          order.refunded(),
          order.currency());
    }
  }
}
