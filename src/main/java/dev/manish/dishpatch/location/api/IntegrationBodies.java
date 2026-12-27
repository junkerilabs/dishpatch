package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.IntegrationConnectionCheck.ConnectionResult;
import dev.manish.dishpatch.location.IntegrationProvider;
import dev.manish.dishpatch.location.application.IntegrationSettings.Changes;
import dev.manish.dishpatch.location.application.IntegrationSettings.View;
import dev.manish.dishpatch.shared.web.IfMatch;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;

/** The bodies of the integration endpoints, the same for owners and operators. */
final class IntegrationBodies {

  private IntegrationBodies() {}

  static List<IntegrationResponse> list(List<View> views) {
    return views.stream().map(IntegrationResponse::of).toList();
  }

  static ResponseEntity<IntegrationResponse> respond(View view) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(view.version()).formattedTag())
        .body(IntegrationResponse.of(view));
  }

  /**
   * What to change. A part left out stays as it is.
   *
   * @param settings the settings that are not secret, replacing them all
   * @param secrets the secrets to replace, by name; written only, never read back
   * @param enabled true to turn the integration on, false to turn it off
   */
  @Schema(name = "IntegrationRequest")
  record IntegrationRequest(
      @Schema(
              description =
                  "The settings that are not secret, replacing them all. DOORDASH takes developerId"
                      + " and keyId from an access key in DoorDash's Developer Portal",
              example = "{\"developerId\": \"d8d7ec84-…\", \"keyId\": \"c1f2a7b0-…\"}")
          @Size(max = 10) Map<@Size(max = 60) String, @NotNull @Size(max = 200) String> settings,
      @Schema(
              description =
                  "The secrets to replace, by name; the others are kept. Written only. DOORDASH"
                      + " takes signingSecret, from the same access key, and webhookAuthorization:"
                      + " a value of at least 32 characters you make up and also enter in the"
                      + " Developer Portal as the webhook's Basic Auth value. The webhook's address"
                      + " is /webhooks/doordash/{locationId} on this API")
          @Size(max = 10) Map<@Size(max = 60) String, @NotNull @Size(max = 500) String> secrets,
      @Schema(description = "Whether it is used; it can be on only once everything is saved")
          Boolean enabled) {

    Changes toChanges() {
      return new Changes(settings, secrets, enabled);
    }

    /** Leaves the secrets out of logs. */
    @Override
    public String toString() {
      return "IntegrationRequest[enabled=%s]".formatted(enabled);
    }
  }

  /**
   * An integration, connected or not.
   *
   * @param provider the provider
   * @param connected whether anything is saved
   * @param enabled whether it is on
   * @param settings the settings that are not secret, by name
   * @param secrets each saved secret by name, masked to its last four characters
   * @param version the version a change names in {@code If-Match}; 0 before the first connection
   */
  @Schema(name = "IntegrationResponse")
  record IntegrationResponse(
      IntegrationProvider provider,
      boolean connected,
      boolean enabled,
      Map<String, String> settings,
      Map<String, String> secrets,
      long version) {

    static IntegrationResponse of(View view) {
      return new IntegrationResponse(
          view.provider(),
          view.connected(),
          view.enabled(),
          view.settings(),
          view.secrets(),
          view.version());
    }
  }

  /**
   * What the provider said about the saved credentials.
   *
   * @param connected whether it accepted them
   * @param detail what went wrong, or that they work
   */
  @Schema(name = "IntegrationTestResponse")
  record IntegrationTestResponse(boolean connected, String detail) {

    static IntegrationTestResponse of(ConnectionResult result) {
      return new IntegrationTestResponse(result.connected(), result.detail());
    }
  }
}
