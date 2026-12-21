package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.application.LocationBilling;
import dev.manish.dishpatch.shared.web.SortAllowlist;
import io.swagger.v3.oas.annotations.Operation;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Each location's plan and any billing warning, for the restaurant's managers (KAN-162). It shows
 * the plan's name only: never prices, other plans or the operators' notes.
 */
@RestController
public class PlanStatusController {

  private static final SortAllowlist SORTABLE = SortAllowlist.of("name");

  private final LocationBilling billing;

  /**
   * Creates the controller.
   *
   * @param billing the billing use cases
   */
  public PlanStatusController(LocationBilling billing) {
    this.billing = billing;
  }

  /**
   * A page of the restaurant's locations with their plan and billing state.
   *
   * @param pageable the page, sorted by name
   * @return the statuses
   */
  @GetMapping("/api/v1/admin/billing")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(operationId = "listPlanStatuses", summary = "List each location's plan and warnings")
  public PagedModel<BillingResponses.PlanStatusResponse> listPlanStatuses(
      @ParameterObject @PageableDefault(size = 50, sort = "name") Pageable pageable) {
    return new PagedModel<>(
        billing.statuses(SORTABLE.apply(pageable)).map(BillingResponses.PlanStatusResponse::of));
  }
}
