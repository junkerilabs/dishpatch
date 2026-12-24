package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.application.LocationImages;
import dev.manish.dishpatch.shared.media.AttachUploadResponses;
import dev.manish.dishpatch.shared.media.ImageRequest;
import dev.manish.dishpatch.shared.media.ImageUploadRequest;
import dev.manish.dishpatch.shared.media.SignUploadResponses;
import dev.manish.dishpatch.shared.media.UploadTicket;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.util.UUID;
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
 * A location's photo (KAN-82). Staff ask for a signed upload, send the file straight to the picture
 * store, then attach the upload by its id; the API checks it before it is shown.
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
   * @param file the file's type and size
   * @param accessToken the caller's token
   * @return where to send the file
   */
  @PostMapping("/image-uploads")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(operationId = "signLocationImageUpload", summary = "Sign a location photo upload")
  @ApiResponse(responseCode = "200", description = "OK")
  @SignUploadResponses
  public UploadTicket signLocationImageUpload(
      @PathVariable UUID locationId,
      @Valid @RequestBody ImageUploadRequest file,
      @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    return images.ticket(locationId, file);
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
  @AttachUploadResponses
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
}
