package dev.manish.dishpatch.printing.api;

import dev.manish.dishpatch.payment.DrawerReports;
import dev.manish.dishpatch.payment.GiftCardSlips;
import dev.manish.dishpatch.printing.application.PrintHistory;
import dev.manish.dishpatch.printing.application.PrintRequests;
import dev.manish.dishpatch.printing.domain.PrintDocument;
import dev.manish.dishpatch.printing.domain.PrintJob;
import dev.manish.dishpatch.printing.domain.PrintOutcome;
import dev.manish.dishpatch.printing.domain.PrintReason;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import dev.manish.dishpatch.shared.web.SortAllowlist;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Reprinting orders, printing test pages and reading what printed (KAN-141). Printing happens in
 * the background, so the requests answer 202 and the history shows how each job ended. Staff and
 * managers act only at their own locations (BR-007).
 */
@RestController
public class PrintJobController {

  static final String ORDER_JOBS = "/api/v1/locations/{locationId}/orders/{orderId}/print-jobs";
  static final String TICKET_PRINT =
      "/api/v1/locations/{locationId}/kitchen-tickets/{orderId}/print";
  static final String DRAWER_JOBS =
      "/api/v1/locations/{locationId}/drawer-sessions/{sessionId}/print-jobs";
  static final String SALES_JOBS = "/api/v1/locations/{locationId}/day-sales/print-jobs";
  static final String GIFT_CARD_JOBS =
      "/api/v1/locations/{locationId}/gift-cards/{cardId}/print-jobs";
  static final String TEST_PRINT = "/api/v1/locations/{locationId}/printers/{printerId}/test-print";

  private static final SortAllowlist SORTS = SortAllowlist.of("createdAt");

  private final PrintRequests requests;
  private final PrintHistory history;
  private final DrawerReports drawers;
  private final GiftCardSlips giftCards;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param requests schedules reprints and test pages
   * @param history reads print jobs
   * @param drawers says who may read what a drawer session came to
   * @param giftCards finds gift cards
   * @param managedLocations reads the locations a staff member works at
   */
  public PrintJobController(
      PrintRequests requests,
      PrintHistory history,
      DrawerReports drawers,
      GiftCardSlips giftCards,
      ManagedLocations managedLocations) {
    this.requests = requests;
    this.history = history;
    this.drawers = drawers;
    this.giftCards = giftCards;
    this.managedLocations = managedLocations;
  }

  /**
   * Prints one document of an order again on the location's printers.
   *
   * @param locationId the location
   * @param orderId the order
   * @param request the document
   * @param accessToken the caller
   * @return an empty 202
   */
  @PostMapping(ORDER_JOBS)
  @PreAuthorize("hasRole('STAFF')")
  @Operation(summary = "Print an order's kitchen ticket or receipt again")
  @ApiResponse(responseCode = "202", description = "Accepted: the job runs in the background")
  @ApiResponse(
      responseCode = "400",
      description = "The document is missing or cannot be reprinted",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "403",
      description = "The caller does not work at this location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "404",
      description = "The location has no such order",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "409",
      description = "None of the location's printers prints this kind of document",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The station makes nothing of the order",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> reprintOrder(
      @PathVariable UUID locationId,
      @PathVariable UUID orderId,
      @RequestBody ReprintRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    staff.requireWorksAt(locationId);
    if (request.paymentId() != null) {
      if (request.document() != PrintDocument.CUSTOMER_RECEIPT || request.stationId() != null) {
        throw new DomainException(
            PlatformErrorCode.VALIDATION_FAILED, "Only a CUSTOMER_RECEIPT prints for one payment.");
      }
      requests.printPaymentReceipt(locationId, orderId, request.paymentId(), staff.userId());
    } else if (request.stationId() == null) {
      requests.reprint(locationId, orderId, request.document(), staff.userId());
    } else if (request.document() == PrintDocument.KITCHEN_TICKET) {
      requests.reprintStation(locationId, orderId, request.stationId(), staff.userId());
    } else {
      throw new DomainException(
          PlatformErrorCode.VALIDATION_FAILED, "Only a KITCHEN_TICKET prints for one station.");
    }
    return ResponseEntity.accepted().build();
  }

  /**
   * Prints a ticket from a kitchen screen (KAN-451). A paired screen prints nothing else: a receipt
   * may say how to reach the guest.
   *
   * @param locationId the location
   * @param orderId the order
   * @param stationId the screen's station
   * @param accessToken the caller
   * @return an empty 202
   */
  @PostMapping(TICKET_PRINT)
  @PreAuthorize("hasAnyRole('STAFF', 'DEVICE_KITCHEN')")
  @Operation(
      operationId = "printKitchenTicket",
      summary = "Print a kitchen ticket from a kitchen screen, once for each request")
  @ApiResponse(responseCode = "202", description = "Accepted: the job runs in the background")
  @ApiResponse(
      responseCode = "404",
      description = "The location has no such order",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The location has no kitchen printer in use",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The station makes nothing of the order",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> printKitchenTicket(
      @PathVariable UUID locationId,
      @PathVariable UUID orderId,
      @Parameter(description = "Print only what this station makes; leave out for the whole order")
          @RequestParam(required = false)
          UUID stationId,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    staff.requireWorksAt(locationId);
    // A screen is no person, so its print names nobody.
    UUID person = TokenAudience.DEVICE.isFor(accessToken) ? null : staff.userId();
    if (stationId == null) {
      requests.reprint(locationId, orderId, PrintDocument.KITCHEN_TICKET, person);
    } else {
      requests.reprintStation(locationId, orderId, stationId, person);
    }
    return ResponseEntity.accepted().build();
  }

  /**
   * Pages what printed for an order, newest first.
   *
   * @param locationId the location
   * @param orderId the order
   * @param pageable the page number and size
   * @param accessToken the caller
   * @return one page of print jobs
   */
  @GetMapping(ORDER_JOBS)
  @PreAuthorize("hasRole('STAFF')")
  @Operation(summary = "Page an order's print jobs and how each ended")
  // Listing any response replaces the 200 springdoc infers; with no content it is read from the
  // return type.
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "403",
      description = "The caller does not work at this location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public PagedModel<PrintJobResponse> listOrderPrintJobs(
      @PathVariable UUID locationId,
      @PathVariable UUID orderId,
      @ParameterObject @PageableDefault(sort = "createdAt", direction = Sort.Direction.DESC)
          Pageable pageable,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember.signedIn(accessToken, managedLocations).requireWorksAt(locationId);
    return new PagedModel<>(
        history.forOrder(locationId, orderId, SORTS.apply(pageable)).map(PrintJobResponse::from));
  }

  /**
   * Prints what a till's drawer session came to on the location's receipt printers.
   *
   * @param locationId the location
   * @param sessionId the drawer session
   * @param accessToken a manager, an owner, or whoever closed it
   * @return an empty 202
   */
  @PostMapping(DRAWER_JOBS)
  @PreAuthorize("hasRole('STAFF')")
  @Operation(
      operationId = "printDrawerSession",
      summary = "Print what a till's drawer session came to")
  @ApiResponse(responseCode = "202", description = "Accepted: the job runs in the background")
  @ApiResponse(
      responseCode = "403",
      description = "The caller is no manager and did not close the drawer",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "404",
      description = "The location has no such session",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The location has no receipt printer in use",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> printDrawerSession(
      @PathVariable UUID locationId,
      @PathVariable UUID sessionId,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    drawers.read(locationId, sessionId, staff);
    requests.printDrawerReport(locationId, sessionId, staff.userId());
    return ResponseEntity.accepted().build();
  }

  /**
   * Prints what a location sold on one day on its receipt printers.
   *
   * @param locationId the location
   * @param date the day, or null for today
   * @param mine whether a manager wants only their own sales
   * @param accessToken the caller, who gets their own sales unless they manage the location
   * @return an empty 202
   */
  @PostMapping(SALES_JOBS)
  @PreAuthorize("hasRole('STAFF')")
  @Operation(
      operationId = "printDaySales",
      summary = "Print what a location sold on one day",
      description =
          "Managers and owners print everyone's sales, and staff only the orders they took"
              + " themselves, as getDaySales shows them.")
  @ApiResponse(responseCode = "202", description = "Accepted: the job runs in the background")
  @ApiResponse(
      responseCode = "403",
      description = "The caller does not work at this location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The location has no receipt printer in use",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> printDaySales(
      @PathVariable UUID locationId,
      @Parameter(description = "The day in the location's time zone; today when left out")
          @RequestParam(required = false)
          @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
          LocalDate date,
      @Parameter(description = "Only the caller's own, which is all that staff get anyway")
          @RequestParam(defaultValue = "false")
          boolean mine,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    staff.requireWorksAt(locationId);
    requests.printDaySales(
        locationId, date, mine || !staff.manager() ? staff.userId() : null, staff.userId());
    return ResponseEntity.accepted().build();
  }

  /**
   * Prints the slip of a gift card on the location's receipt printers.
   *
   * @param locationId the location
   * @param cardId the gift card
   * @param accessToken the staff member at the till
   * @return an empty 202
   */
  @PostMapping(GIFT_CARD_JOBS)
  @PreAuthorize("hasRole('STAFF') and principal.hasClaim('device')")
  @Operation(
      operationId = "printGiftCard",
      summary = "Print the slip of a gift card",
      description = "With its code and what is on it now. The guest pays with it.")
  @ApiResponse(responseCode = "202", description = "Accepted: the job runs in the background")
  @ApiResponse(
      responseCode = "404",
      description = "The restaurant has no such gift card",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The location has no receipt printer in use",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> printGiftCard(
      @PathVariable UUID locationId,
      @PathVariable UUID cardId,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    staff.requireWorksAt(locationId);
    giftCards.of(cardId);
    requests.printGiftCard(locationId, cardId, staff.userId());
    return ResponseEntity.accepted().build();
  }

  /**
   * Prints a test page on one printer.
   *
   * @param locationId the location
   * @param printerId the printer
   * @param accessToken the caller
   * @return an empty 202
   */
  @PostMapping(TEST_PRINT)
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(summary = "Print a test page on a printer")
  @ApiResponse(responseCode = "202", description = "Accepted: the job runs in the background")
  @ApiResponse(
      responseCode = "403",
      description = "The caller does not work at this location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "404",
      description = "The location has no such printer",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> printTestPage(
      @PathVariable UUID locationId,
      @PathVariable UUID printerId,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    staff.requireWorksAt(locationId);
    requests.testPrint(locationId, printerId, staff.userId());
    return ResponseEntity.accepted().build();
  }

  /**
   * A document to print again. The constraint documents the rule; {@link PrintRequests} checks it
   * once the caller is known to be allowed, because Spring validates a {@code @Valid} body before
   * method security runs.
   *
   * @param document {@code KITCHEN_TICKET} or {@code CUSTOMER_RECEIPT}
   * @param stationId the one kitchen station whose part to print (KAN-389), or null for all of it
   */
  public record ReprintRequest(
      @NotNull @Schema(allowableValues = {"KITCHEN_TICKET", "CUSTOMER_RECEIPT", "TEST_PAGE"})
          PrintDocument document,
      @Schema(
              description =
                  "With KITCHEN_TICKET: print only what this station makes, on its printers. When"
                      + " it has none, on those for whole orders, or else on the other kitchen"
                      + " printers. Leave out to print the order's tickets as when it was new")
          UUID stationId,
      @Schema(
              description =
                  "With CUSTOMER_RECEIPT: a payment that a till took. Prints that guest's own"
                      + " receipt: the dishes they paid for with their share of the tax and the"
                      + " fees, or the whole order and their payment when they paid an amount")
          UUID paymentId) {}

  /**
   * One document sent to one printer, or one that no printer of the location prints.
   *
   * @param id the job id
   * @param printerId the printer; absent when no printer of the location prints the document, and
   *     then {@code outcome} is {@code NOT_RECEIVED}
   * @param printerName the printer's name when the job ran; absent with {@code printerId}
   * @param document what was printed
   * @param reason why
   * @param requestedBy the staff member who asked; absent for automatic printing and for a kitchen
   *     screen
   * @param stationNames the kitchen stations whose part of the order it is; absent for a whole one
   * @param outcome how it ended
   * @param createdAt when it ran
   */
  public record PrintJobResponse(
      UUID id,
      @Schema(
              description =
                  "The printer; absent, with printerName, when none of the location's printers"
                      + " prints this kind of document. The outcome is NOT_RECEIVED then")
          UUID printerId,
      String printerName,
      // A drawer report belongs to no order, so it never appears here.
      @Schema(allowableValues = {"KITCHEN_TICKET", "CUSTOMER_RECEIPT", "TEST_PAGE"})
          PrintDocument document,
      // A claim-code page is never recorded as a print job (KAN-269), so it never appears here.
      @Schema(allowableValues = {"AUTOMATIC", "REPRINT", "TEST"}) PrintReason reason,
      UUID requestedBy,
      @Schema(
              description =
                  "The kitchen stations whose part of the order it is; absent for a whole order",
              example = "Grill, Fryer")
          String stationNames,
      PrintOutcome outcome,
      Instant createdAt) {

    static PrintJobResponse from(PrintJob job) {
      return new PrintJobResponse(
          job.getId(),
          job.getPrinterId().orElse(null),
          job.getPrinterName().orElse(null),
          job.getDocument(),
          job.getReason(),
          job.getRequestedBy().orElse(null),
          job.getStationNames().orElse(null),
          job.getOutcome().orElse(null),
          job.getCreatedAt());
    }
  }
}
