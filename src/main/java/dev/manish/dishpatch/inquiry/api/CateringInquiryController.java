package dev.manish.dishpatch.inquiry.api;

import dev.manish.dishpatch.inquiry.CateringInquiryView;
import dev.manish.dishpatch.inquiry.InquiryStatus;
import dev.manish.dishpatch.inquiry.application.CateringInquiryService;
import dev.manish.dishpatch.inquiry.application.CateringInquiryService.Entry;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.security.RequiresTurnstile;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.IfMatchResponses;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import dev.manish.dishpatch.shared.web.SortAllowlist;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import java.util.Optional;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Anyone may ask a location to cater an event, without an account; its staff read the inquiries and
 * note how far they got (KAN-300). Staff and managers act at the locations they work at, owners at
 * every one (BR-007).
 */
@RestController
@RequestMapping("/api/v1/locations/{locationId}/catering-inquiries")
public class CateringInquiryController {

  private static final String INQUIRY = "/{inquiryId}";

  private static final SortAllowlist SORTS = SortAllowlist.of("receivedAt", "eventAt");

  private final CateringInquiryService inquiries;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param inquiries takes the inquiries and keeps their status
   * @param managedLocations the locations each staff member works at
   */
  public CateringInquiryController(
      CateringInquiryService inquiries, ManagedLocations managedLocations) {
    this.inquiries = inquiries;
    this.managedLocations = managedLocations;
  }

  /**
   * Takes a request to cater an event. The guest and the location are emailed.
   *
   * @param locationId the location asked
   * @param request the event and who asks
   * @return the inquiry's id
   */
  @PostMapping
  @PermitAll
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(summary = "Ask a location to cater an event too large or custom to order online")
  @ApiResponse(
      responseCode = "201",
      description = "Received",
      content = @Content(schema = @Schema(implementation = CateringInquiryReceipt.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The location takes no catering inquiries, or the event time is not accepted",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  @RequiresTurnstile(action = "catering-inquiry")
  public CateringInquiryReceipt sendCateringInquiry(
      @PathVariable UUID locationId, @Valid @RequestBody SendCateringInquiryRequest request) {
    CateringInquiryView received = inquiries.send(locationId, request.request(), request.contact());
    return new CateringInquiryReceipt(received.id(), received.receivedAt());
  }

  /**
   * Pages a location's inquiries, the newest first.
   *
   * @param locationId the location
   * @param status only this status, or all when left out
   * @param pageable the page number, size and sort
   * @param accessToken the signed-in staff member
   * @return one page of inquiries
   */
  @GetMapping
  @PreAuthorize("hasRole('STAFF')")
  @Operation(summary = "Page a location's catering inquiries")
  @ApiResponse(responseCode = "200", description = "OK", useReturnTypeSchema = true)
  public ResponseEntity<PagedModel<CateringInquiryResponse>> listCateringInquiries(
      @PathVariable UUID locationId,
      @RequestParam(required = false) InquiryStatus status,
      @ParameterObject
          @PageableDefault(size = 20, sort = "receivedAt", direction = Sort.Direction.DESC)
          Pageable pageable,
      @AuthenticationPrincipal Jwt accessToken) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(
            new PagedModel<>(
                inquiries
                    .page(
                        staff(accessToken),
                        locationId,
                        Optional.ofNullable(status),
                        SORTS.apply(pageable))
                    .map(CateringInquiryResponse::of)));
  }

  /**
   * Reads one inquiry, with the version that a change sends back.
   *
   * @param locationId the location
   * @param inquiryId the inquiry
   * @param accessToken the signed-in staff member
   * @return the inquiry
   */
  @GetMapping(INQUIRY)
  @PreAuthorize("hasRole('STAFF')")
  @Operation(summary = "Read a catering inquiry")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers =
          @Header(
              name = HttpHeaders.ETAG,
              description = "Send it back in If-Match",
              schema = @Schema(type = "string")),
      content = @Content(schema = @Schema(implementation = CateringInquiryResponse.class)))
  public ResponseEntity<CateringInquiryResponse> getCateringInquiry(
      @PathVariable UUID locationId,
      @PathVariable UUID inquiryId,
      @AuthenticationPrincipal Jwt accessToken) {
    return respond(inquiries.read(staff(accessToken), locationId, inquiryId));
  }

  /**
   * Marks an inquiry new, contacted, won or lost.
   *
   * @param locationId the location
   * @param inquiryId the inquiry
   * @param ifMatch the version the caller last read
   * @param request the status
   * @param accessToken the signed-in staff member
   * @return the inquiry with its new version
   */
  @PatchMapping(INQUIRY + "/status")
  @PreAuthorize("hasRole('STAFF')")
  @Operation(summary = "Mark a catering inquiry new, contacted, won or lost")
  @IfMatchResponses
  public ResponseEntity<CateringInquiryResponse> changeCateringInquiryStatus(
      @PathVariable UUID locationId,
      @PathVariable UUID inquiryId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody InquiryStatusRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    return respond(
        inquiries.mark(
            staff(accessToken), locationId, inquiryId, IfMatch.require(ifMatch), request.status()));
  }

  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  private static ResponseEntity<CateringInquiryResponse> respond(Entry entry) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(entry.version()).formattedTag())
        .cacheControl(CacheControl.noStore())
        .body(CateringInquiryResponse.of(entry));
  }
}
