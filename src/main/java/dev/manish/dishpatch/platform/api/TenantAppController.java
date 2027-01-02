package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.TenantProfiles;
import dev.manish.dishpatch.platform.domain.CustomerApp;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.IfMatchResponses;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Operators say which app in the stores is a restaurant's own (KAN-431). Its website then opens in
 * the app on a phone that has it, and shows the way to the app on one that doesn't.
 */
@RestController
@RequestMapping("/api/v1/platform/tenants/{tenantId}/customer-app")
@PreAuthorize("hasRole('OPERATOR')")
public class TenantAppController {

  private final TenantProfiles profiles;

  TenantAppController(TenantProfiles profiles) {
    this.profiles = profiles;
  }

  /**
   * The restaurant's app as the stores have it.
   *
   * @param tenantId the restaurant
   * @return the app with the restaurant's version; empty before it is in a store
   */
  @GetMapping
  @Operation(operationId = "getTenantApp", summary = "Read a restaurant's app in the stores")
  public ResponseEntity<CustomerAppBody> getTenantApp(@PathVariable UUID tenantId) {
    return withVersion(profiles.get(tenantId));
  }

  /**
   * Replaces the restaurant's app in the stores. Its id is chosen once and stays.
   *
   * @param tenantId the restaurant
   * @param ifMatch the version the operator read
   * @param request the app; what is left out is cleared
   * @return the app with the restaurant's new version
   */
  @PutMapping
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(operationId = "updateTenantApp", summary = "Change a restaurant's app in the stores")
  @IfMatchResponses
  public ResponseEntity<CustomerAppBody> updateTenantApp(
      @PathVariable UUID tenantId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody CustomerAppBody request) {
    return withVersion(
        profiles.changeCustomerApp(tenantId, IfMatch.require(ifMatch), request.toCustomerApp()));
  }

  private static ResponseEntity<CustomerAppBody> withVersion(Tenant tenant) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(tenant.getVersion()).formattedTag())
        .body(CustomerAppBody.of(tenant.getCustomerApp()));
  }

  /**
   * A restaurant's app in the stores.
   *
   * @param storeId the app's id, the same in both stores, such as {@code com.momohouse.app}. Once
   *     set it can't change
   * @param appleTeamId the ten characters of the Apple team that publishes the iPhone app
   * @param androidCertificates the SHA-256 fingerprints of the keys that sign the Android app, as
   *     Google Play shows them: 32 pairs with colons between them
   * @param appStoreUrl its page in the App Store
   * @param playStoreUrl its page in Google Play
   */
  @Schema(name = "CustomerApp")
  record CustomerAppBody(
      @Size(max = 155) @Pattern(regexp = CustomerApp.STORE_ID) String storeId,
      @Pattern(regexp = CustomerApp.APPLE_TEAM_ID) String appleTeamId,
      @Size(max = 5) List<@Pattern(regexp = CustomerApp.CERTIFICATE) String> androidCertificates,
      @Size(max = 2048) @Pattern(regexp = CustomerApp.APP_STORE_PAGE) String appStoreUrl,
      @Size(max = 2048) @Pattern(regexp = CustomerApp.PLAY_STORE_PAGE) String playStoreUrl) {

    static CustomerAppBody of(CustomerApp app) {
      return new CustomerAppBody(
          app.storeId(),
          app.appleTeamId(),
          app.androidCertificates(),
          app.appStoreUrl(),
          app.playStoreUrl());
    }

    CustomerApp toCustomerApp() {
      try {
        return new CustomerApp(
            storeId,
            appleTeamId,
            androidCertificates == null ? List.of() : androidCertificates,
            appStoreUrl,
            playStoreUrl);
      } catch (IllegalArgumentException e) {
        throw new DomainException(PlatformErrorCode.VALIDATION_FAILED, e.getMessage());
      }
    }
  }
}
