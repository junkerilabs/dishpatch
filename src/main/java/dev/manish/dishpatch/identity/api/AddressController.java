package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.application.CustomerAddresses;
import dev.manish.dishpatch.identity.application.CustomerAddresses.SavedAddress;
import dev.manish.dishpatch.identity.domain.CustomerAddress.AddressDetails;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import dev.manish.dishpatch.shared.web.SortAllowlist;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.net.URI;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The signed-in customer's saved delivery addresses (KAN-72). Each customer sees and changes only
 * their own; another customer's address answers 404.
 */
@RestController
@RequestMapping("/api/v1/me/addresses")
@PreAuthorize("hasRole('CUSTOMER')")
public class AddressController {

  private static final SortAllowlist SORTABLE = SortAllowlist.of("createdAt");

  private final CustomerAddresses addresses;

  /**
   * Creates the controller.
   *
   * @param addresses the customer's addresses
   */
  public AddressController(CustomerAddresses addresses) {
    this.addresses = addresses;
  }

  /**
   * Lists the customer's addresses, newest first.
   *
   * @param accessToken the caller's access token, whose subject is the user id
   * @param pageable the page; only {@code createdAt} may be sorted on
   * @return a page of addresses
   */
  @GetMapping
  @Operation(operationId = "listAddresses", summary = "List the signed-in customer's addresses")
  @ApiResponse(responseCode = "200", description = "OK")
  public PagedModel<AddressResponse> list(
      @AuthenticationPrincipal Jwt accessToken,
      @ParameterObject
          @PageableDefault(size = 50, sort = "createdAt", direction = Sort.Direction.DESC)
          Pageable pageable) {
    return new PagedModel<>(
        addresses.list(userId(accessToken), SORTABLE.apply(pageable)).map(AddressResponse::of));
  }

  /**
   * Saves a new address. The customer's first address becomes the default.
   *
   * @param accessToken the caller's access token
   * @param request the address
   * @return the saved address with its {@code Location} and {@code ETag}
   */
  @PostMapping
  @Operation(operationId = "createAddress", summary = "Save a new address")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers = {
        @Header(name = HttpHeaders.LOCATION, description = "The new address"),
        @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match")
      },
      content = @Content(schema = @Schema(implementation = AddressResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The customer already saved the most addresses they may",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<AddressResponse> create(
      @AuthenticationPrincipal Jwt accessToken, @Valid @RequestBody AddressRequest request) {
    SavedAddress saved =
        addresses.create(userId(accessToken), request.toDetails(), request.isDefault());
    return ResponseEntity.created(URI.create("/api/v1/me/addresses/%s".formatted(saved.id())))
        .eTag(IfMatch.etag(saved.version()).formattedTag())
        .body(AddressResponse.of(saved));
  }

  /**
   * Reads one address with its {@code ETag}.
   *
   * @param accessToken the caller's access token
   * @param addressId the address id
   * @return the address
   */
  @GetMapping("/{addressId}")
  @Operation(operationId = "getAddress", summary = "Read a saved address")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"),
      content = @Content(schema = @Schema(implementation = AddressResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "The customer has no such address",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<AddressResponse> get(
      @AuthenticationPrincipal Jwt accessToken, @PathVariable UUID addressId) {
    return respond(addresses.get(userId(accessToken), addressId));
  }

  /**
   * Replaces an address.
   *
   * @param accessToken the caller's access token
   * @param addressId the address id
   * @param ifMatch the {@code ETag} from the last read
   * @param request the new address
   * @return the changed address with its new {@code ETag}
   */
  @PutMapping("/{addressId}")
  @Operation(operationId = "updateAddress", summary = "Change a saved address")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The new version"),
      content = @Content(schema = @Schema(implementation = AddressResponse.class)))
  @ApiResponse(
      responseCode = "412",
      description = "The address changed since the If-Match version was read",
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
  public ResponseEntity<AddressResponse> update(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID addressId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody AddressRequest request) {
    return respond(
        addresses.update(
            userId(accessToken),
            addressId,
            IfMatch.require(ifMatch),
            request.toDetails(),
            request.isDefault()));
  }

  /**
   * Removes an address.
   *
   * @param accessToken the caller's access token
   * @param addressId the address id
   * @return an empty 204
   */
  @DeleteMapping("/{addressId}")
  @Operation(operationId = "deleteAddress", summary = "Remove a saved address")
  @ApiResponse(responseCode = "204", description = "No Content")
  public ResponseEntity<Void> delete(
      @AuthenticationPrincipal Jwt accessToken, @PathVariable UUID addressId) {
    addresses.delete(userId(accessToken), addressId);
    return ResponseEntity.noContent().build();
  }

  private static ResponseEntity<AddressResponse> respond(SavedAddress address) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(address.version()).formattedTag())
        .body(AddressResponse.of(address));
  }

  private static UUID userId(Jwt accessToken) {
    return UUID.fromString(accessToken.getSubject());
  }

  /**
   * A delivery address.
   *
   * @param label a name such as Home, or null
   * @param line1 street and number
   * @param line2 apartment or unit, or null
   * @param city the city or town
   * @param region the state or region
   * @param postalCode the ZIP or postal code
   * @param countryCode the ISO 3166-1 alpha-2 country code
   * @param instructions notes for the driver, or null
   * @param isDefault whether checkout suggests it first
   */
  @Schema(name = "SavedAddressRequest")
  record AddressRequest(
      @Size(max = 50) String label,
      @NotBlank @Size(max = 200) String line1,
      @Size(max = 200) String line2,
      @NotBlank @Size(max = 100) String city,
      @NotBlank @Size(max = 100) String region,
      @NotBlank @Size(max = 20) String postalCode,
      @NotBlank @Pattern(regexp = "[A-Z]{2}") @Schema(example = "US") String countryCode,
      @Size(max = 500) String instructions,
      boolean isDefault) {

    AddressDetails toDetails() {
      return new AddressDetails(
          label, line1, line2, city, region, postalCode, countryCode, instructions);
    }
  }

  /**
   * A saved address. The version travels in the {@code ETag} header.
   *
   * @param id the address id
   * @param label a name such as Home, left out when there is none
   * @param line1 street and number
   * @param line2 apartment or unit, left out when there is none
   * @param city the city or town
   * @param region the state or region
   * @param postalCode the ZIP or postal code
   * @param countryCode the ISO 3166-1 alpha-2 country code
   * @param instructions notes for the driver, left out when there are none
   * @param isDefault whether checkout suggests it first
   * @param latitude degrees north, left out until the address is checked for delivery
   * @param longitude degrees east, left out until the address is checked for delivery
   */
  @Schema(name = "SavedAddress")
  record AddressResponse(
      UUID id,
      String label,
      String line1,
      String line2,
      String city,
      String region,
      String postalCode,
      String countryCode,
      String instructions,
      boolean isDefault,
      @Schema(type = "string") BigDecimal latitude,
      @Schema(type = "string") BigDecimal longitude) {

    static AddressResponse of(SavedAddress address) {
      AddressDetails details = address.details();
      return new AddressResponse(
          address.id(),
          details.label(),
          details.line1(),
          details.line2(),
          details.city(),
          details.region(),
          details.postalCode(),
          details.countryCode(),
          details.instructions(),
          address.isDefault(),
          address.latitude(),
          address.longitude());
    }
  }
}
