package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.application.LocationImages;
import dev.manish.dishpatch.shared.media.UploadTicket;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * A location's photo (KAN-82). Staff ask for signed upload parameters, upload the file straight to
 * Cloudinary, then attach the upload by its id; the API checks it before it is shown.
 */
@RestController
@RequestMapping("/api/v1/admin/locations/{locationId}")
public class LocationImageController {

  private final LocationImages images;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param images the photo use cases
   * @param managedLocations reads the locations a manager works at
   */
  public LocationImageController(LocationImages images, ManagedLocations managedLocations) {
    this.images = images;
    this.managedLocations = managedLocations;
  }

  /**
   * Signs one photo upload for a location.
   *
   * @param locationId the location
   * @param accessToken the caller's token
   * @return the parameters to post with the file
   */
  @PostMapping("/image-uploads")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(operationId = "signLocationImageUpload", summary = "Sign a location photo upload")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "503",
      description = "Image uploads are not set up",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public UploadTicketResponse signLocationImageUpload(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    return UploadTicketResponse.of(images.ticket(locationId));
  }

  /**
   * Shows an uploaded photo on a location.
   *
   * @param locationId the location
   * @param request the upload's id
   * @param accessToken the caller's token
   * @return the location with its new {@code ETag}
   */
  @PutMapping("/image")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(operationId = "setLocationImage", summary = "Show an uploaded photo on a location")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "422",
      description = "No such upload in the location's folder, or not an allowed image",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<AdminLocationResponse> setLocationImage(
      @PathVariable UUID locationId,
      @Valid @RequestBody ImageRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    return LocationManagementController.respond(images.attach(locationId, request.publicId()));
  }

  /**
   * Removes a location's photo.
   *
   * @param locationId the location
   * @param accessToken the caller's token
   * @return the location with its new {@code ETag}
   */
  @DeleteMapping("/image")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(operationId = "removeLocationImage", summary = "Remove a location's photo")
  @ApiResponse(responseCode = "200", description = "OK")
  public ResponseEntity<AdminLocationResponse> removeLocationImage(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    return LocationManagementController.respond(images.remove(locationId));
  }

  /** Managers act only at their own locations (BR-007). */
  private void worksAt(Jwt accessToken, UUID locationId) {
    StaffMember.signedIn(accessToken, managedLocations).requireWorksAt(locationId);
  }

  /**
   * An uploaded photo to show.
   *
   * @param publicId the {@code public_id} Cloudinary answered the upload with
   */
  record ImageRequest(@NotBlank @Size(max = 500) String publicId) {}

  /**
   * The fields to post with the file to {@code uploadUrl}, as Cloudinary names them: {@code
   * api_key}, {@code timestamp}, {@code signature}, {@code folder} and {@code allowed_formats}.
   *
   * @param uploadUrl where to post the file
   * @param apiKey the public API key
   * @param timestamp the signing time in epoch seconds; valid for an hour
   * @param signature the signature
   * @param folder the folder the file goes to
   * @param allowedFormats the formats accepted, comma separated
   */
  @Schema(name = "UploadTicket")
  record UploadTicketResponse(
      String uploadUrl,
      String apiKey,
      long timestamp,
      String signature,
      String folder,
      String allowedFormats) {

    static UploadTicketResponse of(UploadTicket ticket) {
      return new UploadTicketResponse(
          ticket.uploadUrl(),
          ticket.apiKey(),
          ticket.timestamp(),
          ticket.signature(),
          ticket.folder(),
          ticket.allowedFormats());
    }
  }
}
