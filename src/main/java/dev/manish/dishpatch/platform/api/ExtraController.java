package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.Extras;
import dev.manish.dishpatch.shared.web.SortAllowlist;
import io.swagger.v3.oas.annotations.Operation;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** An owner sees the extras the restaurant has and what they cost (KAN-412). */
@RestController
public class ExtraController {

  private static final SortAllowlist SORTABLE = SortAllowlist.of("extra");

  private final Extras extras;

  ExtraController(Extras extras) {
    this.extras = extras;
  }

  /**
   * Pages the restaurant's extras, those that stopped included.
   *
   * @param pageable the page and order
   * @return one page
   */
  @GetMapping("/api/v1/admin/extras")
  @PreAuthorize("hasRole('OWNER')")
  @Operation(
      operationId = "listExtras",
      summary = "List the restaurant's extras, what they cost and any warnings")
  public PagedModel<ExtraResponses.OwnedResponse> listExtras(
      @ParameterObject @PageableDefault(size = 50, sort = "extra") Pageable pageable) {
    return new PagedModel<>(
        extras.owned(SORTABLE.apply(pageable)).map(ExtraResponses.OwnedResponse::of));
  }
}
