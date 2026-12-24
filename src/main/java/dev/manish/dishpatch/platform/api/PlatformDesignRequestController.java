package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.DesignRequests;
import io.swagger.v3.oas.annotations.Operation;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Platform operators work through the design changes restaurants ask for (KAN-312). */
@RestController
@PreAuthorize("hasRole('OPERATOR')")
public class PlatformDesignRequestController {

  static final String PATH = "/api/v1/platform/design-requests";

  static final String TENANT_PATH = "/api/v1/platform/tenants/{tenantId}/design-requests";

  private final DesignRequests requests;

  PlatformDesignRequestController(DesignRequests requests) {
    this.requests = requests;
  }

  /**
   * Pages every restaurant's open requests.
   *
   * @param pageable the page and order
   * @return one page, oldest first unless asked otherwise
   */
  @GetMapping(PATH)
  @Operation(
      operationId = "listOpenDesignRequests",
      summary = "List every restaurant's open design requests")
  public PagedModel<PlatformDesignRequestResponse> listOpenDesignRequests(
      @ParameterObject @PageableDefault(sort = "createdAt") Pageable pageable) {
    return new PagedModel<>(
        requests
            .allOpen(DesignRequestController.SORTABLE.apply(pageable))
            .map(PlatformDesignRequestResponse::of));
  }

  /**
   * Pages one restaurant's requests, open and done.
   *
   * @param tenantId the restaurant
   * @param pageable the page and order
   * @return one page, newest first unless asked otherwise
   */
  @GetMapping(TENANT_PATH)
  @Operation(
      operationId = "listTenantDesignRequests",
      summary = "List a restaurant's design requests")
  public PagedModel<PlatformDesignRequestResponse> listTenantDesignRequests(
      @PathVariable UUID tenantId,
      @ParameterObject @PageableDefault(sort = "createdAt", direction = Sort.Direction.DESC)
          Pageable pageable) {
    return new PagedModel<>(
        requests
            .of(tenantId, DesignRequestController.SORTABLE.apply(pageable))
            .map(PlatformDesignRequestResponse::of));
  }

  /**
   * Marks a request done; doing it twice changes nothing.
   *
   * @param tenantId the restaurant
   * @param requestId the request
   * @return the request, done
   */
  @PostMapping(TENANT_PATH + "/{requestId}/done")
  @Operation(operationId = "finishDesignRequest", summary = "Mark a design request done")
  public PlatformDesignRequestResponse finishDesignRequest(
      @PathVariable UUID tenantId, @PathVariable UUID requestId) {
    return PlatformDesignRequestResponse.of(requests.markDone(tenantId, requestId));
  }
}
