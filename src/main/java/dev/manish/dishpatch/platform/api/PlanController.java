package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.Plans;
import dev.manish.dishpatch.platform.domain.Plan;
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
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The plans platform operators offer restaurants (KAN-162). */
@RestController
@RequestMapping(PlanController.PATH)
@PreAuthorize("hasRole('OPERATOR')")
public class PlanController {

  static final String PATH = "/api/v1/platform/plans";

  private final Plans plans;

  /**
   * Creates the controller.
   *
   * @param plans the plan use cases
   */
  public PlanController(Plans plans) {
    this.plans = plans;
  }

  /**
   * Every plan, offered or not.
   *
   * @return the plans by code
   */
  @GetMapping
  @Operation(operationId = "listPlans", summary = "List the platform's plans")
  public List<PlanResponse> listPlans() {
    return plans.list().stream().map(PlanResponse::of).toList();
  }

  /**
   * Adds a plan.
   *
   * @param operator the operator's access token
   * @param request the plan
   * @return the plan, with its {@code Location} and {@code ETag}
   */
  @PostMapping
  @PreAuthorize("hasRole('OPERATOR_BILLING')")
  @Operation(operationId = "createPlan", summary = "Add a plan")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers = @Header(name = HttpHeaders.ETAG, description = "The version"),
      content = @Content(schema = @Schema(implementation = PlanResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "Another plan has the code",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<PlanResponse> createPlan(
      @AuthenticationPrincipal Jwt operator,
      @Valid @RequestBody PlanRequests.NewPlanRequest request) {
    Plan plan =
        plans.create(
            operatorId(operator),
            request.code(),
            request.terms().toTerms(),
            Boolean.TRUE.equals(request.waivesDishpatchFee()));
    return ResponseEntity.created(URI.create("%s/%s".formatted(PATH, plan.getId())))
        .eTag(IfMatch.etag(plan.getVersion()).formattedTag())
        .body(PlanResponse.of(plan));
  }

  /**
   * Changes a plan's terms and whether it is offered.
   *
   * @param operator the operator's access token
   * @param planId the plan
   * @param ifMatch the {@code ETag} from the last read
   * @param request the new terms
   * @return the plan with its new {@code ETag}
   */
  @PutMapping("/{planId}")
  @PreAuthorize("hasRole('OPERATOR_BILLING')")
  @Operation(operationId = "updatePlan", summary = "Change a plan")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The new version"),
      content = @Content(schema = @Schema(implementation = PlanResponse.class)))
  @ApiResponse(
      responseCode = "412",
      description = "The plan changed since the If-Match version was read",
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
  public ResponseEntity<PlanResponse> updatePlan(
      @AuthenticationPrincipal Jwt operator,
      @PathVariable UUID planId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody PlanRequests.PlanUpdateRequest request) {
    Plan plan =
        plans.update(
            operatorId(operator),
            planId,
            IfMatch.require(ifMatch),
            request.terms().toTerms(),
            request.active());
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(plan.getVersion()).formattedTag())
        .body(PlanResponse.of(plan));
  }

  private static UUID operatorId(Jwt operator) {
    return UUID.fromString(operator.getSubject());
  }
}
