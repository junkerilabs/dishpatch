package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.application.Announcements;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * The announcements a location shows now, for the storefront. Cacheable for a minute, with an
 * {@code ETag} so a repeat request with {@code If-None-Match} gets 304.
 */
@RestController
@PermitAll
public class PublicAnnouncementController {

  private final Announcements announcements;

  /**
   * Creates the controller.
   *
   * @param announcements the announcement reads
   */
  public PublicAnnouncementController(Announcements announcements) {
    this.announcements = announcements;
  }

  /**
   * The announcements a location shows now.
   *
   * @param locationId the location
   * @return the announcements, highest priority first
   */
  @GetMapping("/api/v1/locations/{locationId}/announcements")
  @Operation(operationId = "listAnnouncements", summary = "List a location's current announcements")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-None-Match"))
  @ApiResponse(
      responseCode = "304",
      description = "Not modified since the ETag in If-None-Match",
      content = @Content)
  public ResponseEntity<List<AnnouncementResponse>> list(@PathVariable UUID locationId) {
    return ResponseEntity.ok()
        .cacheControl(PublicLocationController.CACHE)
        .varyBy(PublicLocationController.TENANT_HEADER)
        .body(announcements.showing(locationId).stream().map(AnnouncementResponse::of).toList());
  }
}
