package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.DesignRequests;
import dev.manish.dishpatch.platform.domain.DesignRequest;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import dev.manish.dishpatch.shared.web.SortAllowlist;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** A restaurant's owner asks Dishpatch for design changes and follows them (KAN-312). */
@RestController
@RequestMapping(DesignRequestController.PATH)
@PreAuthorize("hasRole('OWNER')")
public class DesignRequestController {

  static final String PATH = "/api/v1/admin/design-requests";

  static final SortAllowlist SORTABLE = SortAllowlist.of("createdAt");

  private final DesignRequests requests;

  DesignRequestController(DesignRequests requests) {
    this.requests = requests;
  }

  /**
   * Pages the restaurant's requests.
   *
   * @param pageable the page and order
   * @return one page, newest first unless asked otherwise
   */
  @GetMapping
  @Operation(operationId = "listDesignRequests", summary = "List the design changes you asked for")
  public PagedModel<DesignRequestResponse> listDesignRequests(
      @ParameterObject @PageableDefault(sort = "createdAt", direction = Sort.Direction.DESC)
          Pageable pageable) {
    return new PagedModel<>(requests.own(SORTABLE.apply(pageable)).map(DesignRequestResponse::of));
  }

  /**
   * Sends a request to Dishpatch.
   *
   * @param token the owner's access token
   * @param request what they ask for
   * @return the open request
   */
  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(operationId = "sendDesignRequest", summary = "Ask the platform for a design change")
  @ApiResponse(responseCode = "201", description = "Sent to the platform")
  @ApiResponse(
      responseCode = "409",
      description = "The restaurant has the most open requests it may have",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public DesignRequestResponse sendDesignRequest(
      @AuthenticationPrincipal Jwt token, @Valid @RequestBody NewDesignRequest request) {
    return DesignRequestResponse.of(
        requests.send(UUID.fromString(token.getSubject()), request.note()));
  }

  /**
   * A design change to ask for.
   *
   * @param note what should change, in the owner's words
   */
  record NewDesignRequest(
      @Schema(example = "Please put our new logo at the top of the home page.")
          @NotBlank @Size(max = DesignRequest.MAX_NOTE_LENGTH) String note) {

    /** Trims first, so that a note of nothing but spaces of any kind is refused as blank. */
    NewDesignRequest {
      note = note == null ? null : note.strip();
    }
  }
}
