package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.application.Announcements;
import dev.manish.dishpatch.location.domain.Announcement;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Staff endpoints for a location's announcements. */
@RestController
@RequestMapping("/api/v1/admin/locations/{locationId}/announcements")
public class AnnouncementController {

  private final Announcements announcements;

  /**
   * Creates the controller.
   *
   * @param announcements the announcement use cases
   */
  public AnnouncementController(Announcements announcements) {
    this.announcements = announcements;
  }

  /**
   * Lists every announcement of a location, shown or not.
   *
   * @param locationId the location
   * @return the announcements, highest priority first
   */
  @GetMapping
  @PreAuthorize(LocationManagementController.CAN_MANAGE)
  @Operation(operationId = "listAdminAnnouncements", summary = "List a location's announcements")
  @ApiResponse(responseCode = "200", description = "OK")
  public List<AnnouncementResponse> list(@PathVariable UUID locationId) {
    return announcements.list(locationId).stream().map(AnnouncementResponse::of).toList();
  }

  /**
   * Adds an announcement.
   *
   * @param locationId the location
   * @param request the announcement
   * @return the new announcement, with its {@code Location} and {@code ETag}
   */
  @PostMapping
  @PreAuthorize(LocationManagementController.CAN_MANAGE)
  @Operation(operationId = "createAnnouncement", summary = "Add an announcement")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers = {
        @Header(name = HttpHeaders.LOCATION, description = "The new announcement"),
        @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match")
      },
      content = @Content(schema = @Schema(implementation = AnnouncementResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The location has 20 announcements already",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<AnnouncementResponse> create(
      @PathVariable UUID locationId, @Valid @RequestBody AnnouncementRequest request) {
    Announcement created = announcements.create(locationId, request.toContent());
    return ResponseEntity.created(
            URI.create(
                "/api/v1/admin/locations/%s/announcements/%s"
                    .formatted(locationId, created.getId())))
        .eTag(IfMatch.etag(created.getVersion()).formattedTag())
        .body(AnnouncementResponse.of(created));
  }

  /**
   * Replaces an announcement.
   *
   * @param locationId the location
   * @param announcementId the announcement
   * @param ifMatch the {@code ETag} from the last read
   * @param request the announcement
   * @return the announcement with its new {@code ETag}
   */
  @PutMapping("/{announcementId}")
  @PreAuthorize(LocationManagementController.CAN_MANAGE)
  @Operation(operationId = "updateAnnouncement", summary = "Change an announcement")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The new version"),
      content = @Content(schema = @Schema(implementation = AnnouncementResponse.class)))
  @ApiResponse(
      responseCode = "412",
      description = "The announcement changed since the If-Match version was read",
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
  public ResponseEntity<AnnouncementResponse> update(
      @PathVariable UUID locationId,
      @PathVariable UUID announcementId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody AnnouncementRequest request) {
    Announcement updated =
        announcements.update(
            locationId, announcementId, IfMatch.require(ifMatch), request.toContent());
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(updated.getVersion()).formattedTag())
        .body(AnnouncementResponse.of(updated));
  }

  /**
   * Removes an announcement.
   *
   * @param locationId the location
   * @param announcementId the announcement
   * @param ifMatch the {@code ETag} from the last read
   * @return an empty 204
   */
  @DeleteMapping("/{announcementId}")
  @PreAuthorize(LocationManagementController.CAN_MANAGE)
  @Operation(operationId = "deleteAnnouncement", summary = "Remove an announcement")
  @ApiResponse(responseCode = "204", description = "No Content")
  @ApiResponse(
      responseCode = "412",
      description = "The announcement changed since the If-Match version was read",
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
  public ResponseEntity<Void> delete(
      @PathVariable UUID locationId,
      @PathVariable UUID announcementId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    announcements.delete(locationId, announcementId, IfMatch.require(ifMatch));
    return ResponseEntity.noContent().build();
  }
}
