package dev.manish.dishpatch.inquiry.api;

import dev.manish.dishpatch.inquiry.ContactMessageView;
import dev.manish.dishpatch.inquiry.application.ContactMessageService;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.security.RequiresTurnstile;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.SortAllowlist;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Anyone may write to a location from its contact page, without an account, and its staff read the
 * messages (KAN-314). Staff and managers read those of the locations they work at, owners all of
 * them (BR-007).
 */
@RestController
@RequestMapping("/api/v1/locations/{locationId}/contact-messages")
public class ContactMessageController {

  private static final SortAllowlist SORTS = SortAllowlist.of("receivedAt");

  private final ContactMessageService messages;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param messages takes and lists the messages
   * @param managedLocations the locations each staff member works at
   */
  public ContactMessageController(
      ContactMessageService messages, ManagedLocations managedLocations) {
    this.messages = messages;
    this.managedLocations = managedLocations;
  }

  /**
   * Takes a message. The guest and the location are emailed.
   *
   * @param locationId the location it is for
   * @param request the message and who sends it
   * @return the message's id
   */
  @PostMapping
  @PermitAll
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(summary = "Write to a location")
  @ApiResponse(
      responseCode = "201",
      description = "Received",
      content = @Content(schema = @Schema(implementation = ContactMessageReceipt.class)))
  @RateLimitedResponse
  @RequiresTurnstile(action = "contact-message")
  public ContactMessageReceipt sendContactMessage(
      @PathVariable UUID locationId, @Valid @RequestBody SendContactMessageRequest request) {
    ContactMessageView received =
        messages.send(locationId, request.subject(), request.message(), request.sender());
    return new ContactMessageReceipt(received.id(), received.receivedAt());
  }

  /**
   * Pages a location's messages, the newest first.
   *
   * @param locationId the location
   * @param pageable the page number, size and sort
   * @param accessToken the signed-in staff member
   * @return one page of messages
   */
  @GetMapping
  @PreAuthorize("hasRole('STAFF')")
  @Operation(summary = "Page the messages guests wrote to a location")
  @ApiResponse(responseCode = "200", description = "OK", useReturnTypeSchema = true)
  public ResponseEntity<PagedModel<ContactMessageResponse>> listContactMessages(
      @PathVariable UUID locationId,
      @ParameterObject
          @PageableDefault(size = 20, sort = "receivedAt", direction = Sort.Direction.DESC)
          Pageable pageable,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(
            new PagedModel<>(
                messages
                    .page(staff, locationId, SORTS.apply(pageable))
                    .map(ContactMessageResponse::of)));
  }
}
