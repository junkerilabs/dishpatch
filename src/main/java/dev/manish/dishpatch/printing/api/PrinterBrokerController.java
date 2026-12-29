package dev.manish.dishpatch.printing.api;

import dev.manish.dishpatch.printing.application.OwnBrokers;
import dev.manish.dishpatch.printing.application.OwnBrokers.Current;
import dev.manish.dishpatch.printing.domain.BrokerServer;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.IfMatchResponses;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Which MQTT broker a location's printers use: the platform's, or one the restaurant runs itself
 * (KAN-210). Only the owner sees or changes it; the password is written only.
 */
@RestController
@RequestMapping("/api/v1/admin/locations/{locationId}/printer-broker")
@PreAuthorize("hasRole('OWNER')")
public class PrinterBrokerController {

  private static final int DEFAULT_PORT = 8883;
  private static final String DEFAULT_REPLY_TOPIC = "PrintSuccess";
  private static final String DEFAULT_HEARTBEAT_TOPIC = "heartbeat";

  private final OwnBrokers brokers;

  PrinterBrokerController(OwnBrokers brokers) {
    this.brokers = brokers;
  }

  /**
   * Reads which broker a location prints through, with the {@code ETag} a change must send.
   *
   * @param locationId the location
   * @return the broker, without its password
   */
  @GetMapping
  @Operation(summary = "Read which printer broker a location uses")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"),
      content = @Content(schema = @Schema(implementation = PrinterBrokerResponse.class)))
  public ResponseEntity<PrinterBrokerResponse> getPrinterBroker(@PathVariable UUID locationId) {
    return respond(brokers.get(locationId));
  }

  /**
   * Tests a restaurant's own broker and, when it works, prints the location through it. The answer
   * takes as long as the test, up to about ten seconds. The printers have to be set to the same
   * broker, which this does not do.
   *
   * @param locationId the location
   * @param ifMatch the {@code ETag} from the caller's last read; {@code "0"} while the location
   *     uses the platform's broker
   * @param request the broker
   * @return the broker now in use, with the new {@code ETag}
   */
  @PutMapping
  @Operation(summary = "Test a restaurant's own printer broker and print a location through it")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "400",
      description = "A value is missing or malformed",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description =
          "The connection test failed, the broker may not be used, or its password has to be"
              + " entered; the location keeps the broker it had",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<PrinterBrokerResponse> usePrinterBroker(
      @PathVariable UUID locationId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @RequestBody PrinterBrokerRequest request) {
    return respond(
        brokers.use(locationId, IfMatch.require(ifMatch), request.toServer(), request.password()));
  }

  /**
   * Prints a location through the platform's broker again and forgets the restaurant's own, with
   * its password. Its printers get no orders until they are claimed again.
   *
   * @param locationId the location
   * @return no content
   */
  @DeleteMapping
  @Operation(
      summary = "Print a location through the platform's broker again",
      description =
          "The location's printers have to be claimed again, with a code printed through the"
              + " platform's broker; until then they get no orders.")
  @ApiResponse(responseCode = "204", description = "The location uses the platform's broker")
  public ResponseEntity<Void> removePrinterBroker(@PathVariable UUID locationId) {
    brokers.usePlatform(locationId);
    return ResponseEntity.noContent().build();
  }

  private static ResponseEntity<PrinterBrokerResponse> respond(Current current) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(current.version()).formattedTag())
        .body(PrinterBrokerResponse.of(current));
  }

  /**
   * A restaurant's own broker. The constraints document the rules; {@link BrokerServer} checks them
   * once the caller is known to be allowed, because Spring validates a {@code @Valid} body before
   * method security runs.
   *
   * @param host the broker's host name or IPv4 address
   * @param port its port
   * @param tls whether to connect over TLS
   * @param username the account the platform signs in with
   * @param password that account's password
   * @param replyTopic where the printers report on jobs
   * @param heartbeatTopic where the printers send their heartbeats
   */
  public record PrinterBrokerRequest(
      @Schema(
              description = "The broker's host name or IPv4 address, which must be public",
              example = "mqtt.example.com")
          @NotBlank @Size(max = MAX_HOST) @Pattern(regexp = HOST_RULE) String host,
      @Schema(description = "8883 when left out") @Min(1) @Max(65_535) Integer port,
      @Schema(description = "On when left out; a broker without TLS is refused", example = "true")
          Boolean tls,
      @Schema(
              description =
                  "The account the platform signs in with. It must be allowed to publish to every"
                      + " printer's command topic and to read the reply and heartbeat topics",
              example = "coneeko")
          @NotBlank @Size(max = BrokerServer.MAX_NAME_LENGTH) String username,
      @Schema(
              description =
                  "Written only. It can be left out to keep the saved one while the host, port, TLS"
                      + " setting and user name stay the same")
          @Size(max = OwnBrokers.MAX_PASSWORD_LENGTH) String password,
      @Schema(
              description = "Where the printers report on jobs; PrintSuccess when left out",
              example = DEFAULT_REPLY_TOPIC)
          @Size(max = BrokerServer.MAX_NAME_LENGTH) String replyTopic,
      @Schema(
              description = "Where the printers send heartbeats; heartbeat when left out",
              example = DEFAULT_HEARTBEAT_TOPIC)
          @Size(max = BrokerServer.MAX_NAME_LENGTH) String heartbeatTopic) {

    private static final int MAX_HOST = BrokerServer.MAX_HOST_LENGTH;
    private static final String HOST_RULE = BrokerServer.HOST_PATTERN;

    /** The broker these values describe; {@link BrokerServer} refuses bad ones. */
    BrokerServer toServer() {
      return new BrokerServer(
          host,
          Objects.requireNonNullElse(port, DEFAULT_PORT),
          Objects.requireNonNullElse(tls, true),
          username,
          Objects.requireNonNullElse(replyTopic, DEFAULT_REPLY_TOPIC),
          Objects.requireNonNullElse(heartbeatTopic, DEFAULT_HEARTBEAT_TOPIC));
    }

    /** Leaves the password out of logs. */
    @Override
    public String toString() {
      return "PrinterBrokerRequest[host=%s, port=%s, username=%s]".formatted(host, port, username);
    }
  }

  /**
   * The broker a location prints through.
   *
   * @param ownBroker whether it is the restaurant's own
   * @param host the own broker's host; absent, as the rest, for the platform's
   * @param port its port
   * @param tls whether the connection uses TLS
   * @param username the account the platform signs in with
   * @param replyTopic where the printers report on jobs
   * @param heartbeatTopic where the printers send their heartbeats
   */
  public record PrinterBrokerResponse(
      @Schema(
              description =
                  "Whether the location prints through the restaurant's own broker. When false it"
                      + " uses the platform's, and nothing else is given")
          boolean ownBroker,
      String host,
      Integer port,
      Boolean tls,
      String username,
      String replyTopic,
      String heartbeatTopic) {

    static PrinterBrokerResponse of(Current current) {
      return current
          .server()
          .map(own ->
              new PrinterBrokerResponse(
                  true,
                  own.host(),
                  own.port(),
                  own.tls(),
                  own.username(),
                  own.replyTopic(),
                  own.heartbeatTopic()))
          .orElseGet(() -> new PrinterBrokerResponse(false, null, null, null, null, null, null));
    }
  }
}
