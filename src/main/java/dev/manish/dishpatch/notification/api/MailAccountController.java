package dev.manish.dishpatch.notification.api;

import dev.manish.dishpatch.notification.application.MailSettingsView;
import dev.manish.dishpatch.notification.application.OwnMailAccounts;
import dev.manish.dishpatch.notification.application.SaveMailSettings;
import dev.manish.dishpatch.notification.domain.TlsMode;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.IfMatchResponses;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The mail account a restaurant's guests get their emails from: the platform's, or one of the
 * restaurant's own (KAN-61). Only the owner sees or changes it; the password is written only.
 */
@RestController
@RequestMapping("/api/v1/admin/mail-account")
@PreAuthorize("hasRole('OWNER')")
public class MailAccountController {

  private final OwnMailAccounts accounts;

  MailAccountController(OwnMailAccounts accounts) {
    this.accounts = accounts;
  }

  /**
   * Reads the restaurant's mail account, with the {@code ETag} a change must send.
   *
   * @return the account, without its password
   */
  @GetMapping
  @Operation(
      operationId = "getMailAccount",
      summary = "Read the mail account guests' emails come from")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"),
      content = @Content(schema = @Schema(implementation = MailAccountResponse.class)))
  public ResponseEntity<MailAccountResponse> getMailAccount() {
    return respond(accounts.get());
  }

  /**
   * Tests a mail account and, when it works, sends guests' emails through it. The answer takes as
   * long as the test.
   *
   * @param ifMatch the {@code ETag} from the caller's last read; {@code "0"} while the platform's
   *     account is used
   * @param request the account
   * @return the account now in use, with the new {@code ETag}
   */
  @PutMapping
  @Operation(
      operationId = "saveMailAccount",
      summary = "Test a mail account and send guests' emails through it")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "422",
      description =
          "The account stays as it was. MAIL_PASSWORD_REQUIRED: the password has to be entered."
              + " MAIL_SERVER_NOT_ALLOWED: the server has no TLS or no public address."
              + " MAIL_SERVER_UNREACHABLE or MAIL_SIGN_IN_REFUSED: the connection test failed",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public ResponseEntity<MailAccountResponse> saveMailAccount(
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody MailAccountRequest request) {
    return respond(Optional.of(accounts.save(IfMatch.require(ifMatch), request.toSettings())));
  }

  /**
   * Forgets the restaurant's mail account, with its password.
   *
   * @return no content
   */
  @DeleteMapping
  @Operation(
      operationId = "removeMailAccount",
      summary = "Send guests' emails through the platform's account again")
  @ApiResponse(responseCode = "204", description = "The platform's account is used")
  public ResponseEntity<Void> removeMailAccount() {
    accounts.remove();
    return ResponseEntity.noContent().build();
  }

  /**
   * Sends the signed-in owner a test email through the saved account.
   *
   * @param accessToken the signed-in owner
   * @return no content, once the mail server took the email
   */
  @PostMapping("/test-emails")
  @Operation(
      operationId = "sendMailAccountTest",
      summary = "Email yourself a test through the saved mail account",
      description = "Goes to the address the owner signs in with.")
  @ApiResponse(responseCode = "204", description = "The mail server took the email")
  @ApiResponse(
      responseCode = "404",
      description = "The restaurant has no mail account of its own",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description =
          "The email could not be sent: MAIL_SERVER_NOT_ALLOWED, MAIL_SERVER_UNREACHABLE,"
              + " MAIL_SIGN_IN_REFUSED, or MAIL_NOT_ACCEPTED when the server did not take it",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public ResponseEntity<Void> sendMailAccountTest(@AuthenticationPrincipal Jwt accessToken) {
    accounts.sendTest(UUID.fromString(accessToken.getSubject()));
    return ResponseEntity.noContent().build();
  }

  private static ResponseEntity<MailAccountResponse> respond(Optional<MailSettingsView> account) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(account.map(MailSettingsView::version).orElse(0L)).formattedTag())
        .body(MailAccountResponse.of(account));
  }

  /**
   * A restaurant's own mail account.
   *
   * @param host the mail server's name
   * @param port its port
   * @param tlsMode how the connection is protected
   * @param username the account to sign in with
   * @param password that account's password
   * @param fromAddress the sender address
   * @param fromName the sender name
   */
  public record MailAccountRequest(
      @Schema(
              description = "The mail server's name, which must have a public address",
              example = "smtp.example.com")
          @NotBlank @Size(max = 253) @Pattern(regexp = "[^\\p{Cntrl}\\s]*") String host,
      @Schema(example = "587") @NotNull @Min(1) @Max(65_535) Integer port,
      @Schema(
              description =
                  "STARTTLS is usual on port 587, IMPLICIT_TLS on port 465. NONE is refused outside"
                      + " local development")
          @NotNull TlsMode tlsMode,
      @Schema(
              description = "Left out when the server needs no sign-in",
              example = "orders@example.com")
          @Size(max = 320) @Pattern(regexp = "[^\\p{Cntrl}]*") String username,
      @Schema(
              description =
                  "Written only. It can be left out to keep the saved one while the host, port, TLS"
                      + " mode and user name stay the same")
          @Size(max = 1024) String password,
      @Schema(description = "The address guests see", example = "orders@example.com")
          @NotBlank @Email @Size(max = 320) String fromAddress,
      @Schema(description = "The name guests see", example = "Pasta Place")
          @NotBlank @Size(max = 100) @Pattern(regexp = "[^\\p{Cntrl}]*") String fromName) {

    SaveMailSettings toSettings() {
      return new SaveMailSettings(
          host,
          port,
          tlsMode,
          Objects.requireNonNullElse(username, ""),
          Objects.requireNonNullElse(password, ""),
          fromAddress,
          fromName);
    }

    /** Leaves the password out of logs. */
    @Override
    public String toString() {
      return "MailAccountRequest[host=%s, port=%s, tlsMode=%s]".formatted(host, port, tlsMode);
    }
  }

  /**
   * The mail account guests' emails come from.
   *
   * @param ownAccount whether it is the restaurant's own
   * @param host the own account's mail server; absent, as the rest, for the platform's
   * @param port its port
   * @param tlsMode how the connection is protected
   * @param username the account signed in with, empty when the server needs no sign-in
   * @param passwordSet whether a password is saved
   * @param fromAddress the sender address
   * @param fromName the sender name
   */
  public record MailAccountResponse(
      @Schema(
              description =
                  "Whether guests' emails go through the restaurant's own account. When false they"
                      + " go through the platform's with the restaurant's name, and nothing else is"
                      + " given")
          boolean ownAccount,
      String host,
      Integer port,
      TlsMode tlsMode,
      String username,
      Boolean passwordSet,
      String fromAddress,
      String fromName) {

    static MailAccountResponse of(Optional<MailSettingsView> account) {
      return account
          .map(own ->
              new MailAccountResponse(
                  true,
                  own.host(),
                  own.port(),
                  own.tlsMode(),
                  own.username(),
                  own.passwordSet(),
                  own.fromAddress(),
                  own.fromName()))
          .orElseGet(
              () -> new MailAccountResponse(false, null, null, null, null, null, null, null));
    }
  }
}
