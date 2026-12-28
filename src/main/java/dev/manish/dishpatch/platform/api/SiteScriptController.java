package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.SiteScripts;
import dev.manish.dishpatch.platform.domain.SiteScript;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import java.time.Duration;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The custom scripts the storefront loads (KAN-347), cacheable like the design. The page is one of
 * {@link SiteScript.Page}, so no request can get a script for checkout, payment, sign-in, account
 * or admin pages. The code for a placed order has a read of its own, because the storefront runs it
 * in a sealed frame and never on the page.
 */
@RestController
@PermitAll
public class SiteScriptController {

  static final String PATH = SiteDesignController.PATH + "/scripts";
  static final String ORDER_PATH = SiteDesignController.PATH + "/order-scripts";

  private static final CacheControl CACHE =
      CacheControl.maxAge(Duration.ofMinutes(1)).cachePublic();

  private final SiteScripts scripts;

  /**
   * Creates the controller.
   *
   * @param scripts the scripts
   */
  public SiteScriptController(SiteScripts scripts) {
    this.scripts = scripts;
  }

  /**
   * The scripts that are on for one page.
   *
   * @param page the page
   * @return the scripts, oldest first
   */
  @GetMapping(PATH)
  @Operation(
      operationId = "listSiteScripts",
      summary = "List the custom scripts to load on one page of the website")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-None-Match"))
  @ApiResponse(
      responseCode = "304",
      description = "Not modified since the ETag in If-None-Match",
      content = @Content)
  public ResponseEntity<List<SiteScriptResponse>> listSiteScripts(
      @RequestParam SiteScript.Page page) {
    return cacheable(scripts.on(page).stream().map(SiteScriptResponse::of).toList());
  }

  /**
   * The codes to run once for a placed order.
   *
   * @return the codes of the scripts that are on and have one, oldest first
   */
  @GetMapping(ORDER_PATH)
  @Operation(
      operationId = "listSiteOrderScripts",
      summary = "List the custom code to run once for a placed order",
      description =
          "Run it in a sealed frame that gets the order's number, total and currency only. The"
              + " order page's address must never reach it.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-None-Match"))
  @ApiResponse(
      responseCode = "304",
      description = "Not modified since the ETag in If-None-Match",
      content = @Content)
  public ResponseEntity<List<SiteOrderScriptResponse>> listSiteOrderScripts() {
    return cacheable(scripts.forPlacedOrders().stream().map(SiteOrderScriptResponse::of).toList());
  }

  private static <T> ResponseEntity<T> cacheable(T body) {
    return ResponseEntity.ok().cacheControl(CACHE).varyBy(TenantFilter.HEADER).body(body);
  }
}
