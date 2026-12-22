package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.application.LocationCategories;
import dev.manish.dishpatch.location.application.LocationCategories.PublicCategory;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.annotation.security.PermitAll;
import java.time.Duration;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** The location categories in use, for the storefront and anyone else (KAN-160). */
@RestController
@PermitAll
public class LocationCategoryController {

  private static final CacheControl CACHE =
      CacheControl.maxAge(Duration.ofMinutes(5)).cachePublic();

  private final LocationCategories categories;

  LocationCategoryController(LocationCategories categories) {
    this.categories = categories;
  }

  /**
   * Lists the categories in use.
   *
   * @return the categories in list order, cacheable for five minutes
   */
  @GetMapping("/api/v1/location-categories")
  @Operation(operationId = "listPublicLocationCategories", summary = "List location categories")
  public ResponseEntity<List<PublicCategory>> listPublicLocationCategories() {
    return ResponseEntity.ok().cacheControl(CACHE).body(categories.listInUse());
  }
}
