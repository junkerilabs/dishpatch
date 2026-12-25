package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.application.LocationBilling;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.SortAllowlist;
import io.swagger.v3.oas.annotations.Operation;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Each location's plan and any billing warning, for the restaurant's owners, and for managers at
 * their own locations (KAN-162, KAN-276). It shows the plan's name only: never prices, other plans
 * or the operators' notes.
 */
@RestController
public class PlanStatusController {

  private static final SortAllowlist SORTABLE = SortAllowlist.of("name");

  private final LocationBilling billing;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param billing the billing use cases
   * @param managedLocations reads the locations a manager works at
   */
  public PlanStatusController(LocationBilling billing, ManagedLocations managedLocations) {
    this.billing = billing;
    this.managedLocations = managedLocations;
  }

  /**
   * A page of the caller's locations with their plan and billing state.
   *
   * @param pageable the page, sorted by name
   * @return the statuses
   */
  @GetMapping("/api/v1/admin/billing")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(operationId = "listPlanStatuses", summary = "List each location's plan and warnings")
  public PagedModel<BillingResponses.PlanStatusResponse> listPlanStatuses(
      @ParameterObject @PageableDefault(size = 50, sort = "name") Pageable pageable,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    return new PagedModel<>(
        billing
            .statuses(staff, SORTABLE.apply(pageable))
            .map(BillingResponses.PlanStatusResponse::of));
  }
}
