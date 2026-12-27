package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.application.StaffAuthenticators;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** An owner's sign-in rules for the restaurant's staff (KAN-182). */
@RestController
@RequestMapping("/api/v1/admin/sign-in-settings")
@PreAuthorize("hasRole('OWNER')")
public class StaffSignInSettingsController {

  private final StaffAuthenticators authenticators;

  StaffSignInSettingsController(StaffAuthenticators authenticators) {
    this.authenticators = authenticators;
  }

  /**
   * The restaurant's rules.
   *
   * @return the rules
   */
  @GetMapping
  @Operation(operationId = "getStaffSignInSettings", summary = "Read the staff's sign-in rules")
  public StaffSignInRules get() {
    return new StaffSignInRules(authenticators.isRequired());
  }

  /**
   * Chooses whether every owner, manager and staff member needs an authenticator app.
   *
   * @param accessToken the owner's access token
   * @param rules the new rules
   * @return the rules after the change
   */
  @PutMapping
  @Operation(
      operationId = "changeStaffSignInSettings",
      summary = "Change the staff's sign-in rules",
      description =
          "Requiring an authenticator app answers 409 SECOND_FACTOR_NOT_SET_UP until the owner has"
              + " one. Staff without one can then open only their own account until they set it"
              + " up.")
  public StaffSignInRules change(
      @AuthenticationPrincipal Jwt accessToken, @Valid @RequestBody StaffSignInRules rules) {
    authenticators.require(UUID.fromString(accessToken.getSubject()), rules.secondFactorRequired());
    return new StaffSignInRules(authenticators.isRequired());
  }

  /**
   * The sign-in rules.
   *
   * @param secondFactorRequired whether every staff member needs an authenticator app
   */
  public record StaffSignInRules(@NotNull Boolean secondFactorRequired) {}
}
