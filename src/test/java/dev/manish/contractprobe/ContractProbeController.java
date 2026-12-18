package dev.manish.contractprobe;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Endpoints that exist only to check what the published contract says about real controllers. It
 * sits outside the application's package so component scanning never picks it up; a test imports it
 * explicitly.
 */
@RestController
@Tag(name = "Contract probe")
public class ContractProbeController {

  /** Example body shared by the request and the response. */
  private static final String EXAMPLE = "{\"name\":\"Lunch menu\"}";

  /**
   * A fully documented operation with a path variable and a body.
   *
   * @param probeId the probe's id
   * @param body the new name
   * @return the renamed probe
   */
  @PostMapping("/api/v1/contract-probes/{probeId}")
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      summary = "Rename a probe",
      operationId = "renameProbe",
      requestBody =
          @io.swagger.v3.oas.annotations.parameters.RequestBody(
              content = @Content(examples = @ExampleObject(value = EXAMPLE))))
  @ApiResponse(
      responseCode = "201",
      description = "The renamed probe",
      content =
          @Content(
              schema = @Schema(implementation = Probe.class),
              examples = @ExampleObject(value = EXAMPLE)))
  public Probe rename(@PathVariable String probeId, @RequestBody Probe body) {
    return body;
  }

  /**
   * An operation documented by nothing but its mapping.
   *
   * @return a probe
   */
  @GetMapping("/api/v1/contract-probes")
  public Probe undocumented() {
    return new Probe("unnamed");
  }

  /**
   * The probe resource.
   *
   * @param name its name
   */
  public record Probe(String name) {}
}
