package dev.manish.dishpatch.marketing.api;

import dev.manish.dishpatch.marketing.application.AutomaticEmails;
import dev.manish.dishpatch.marketing.application.AutomaticEmails.EmailView;
import dev.manish.dishpatch.marketing.application.AutomaticEmails.Overview;
import dev.manish.dishpatch.marketing.domain.AutomaticEmail;
import dev.manish.dishpatch.marketing.domain.AutomaticEmail.EmailDraft;
import dev.manish.dishpatch.marketing.domain.EmailKind;
import dev.manish.dishpatch.marketing.domain.EmailOffer;
import dev.manish.dishpatch.marketing.domain.EmailTerms;
import dev.manish.dishpatch.notification.OfferEmails.Preview;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The emails a restaurant sends by itself (KAN-515), for its owner: what each one says and gives,
 * whether it goes out and what it brought in.
 */
@RestController
@RequestMapping(AutomaticEmailController.PATH)
@PreAuthorize("hasRole('OWNER')")
public class AutomaticEmailController {

  static final String PATH = "/api/v1/admin/automatic-emails";

  private final AutomaticEmails emails;

  /**
   * Creates the controller.
   *
   * @param emails reads and changes the emails
   */
  public AutomaticEmailController(AutomaticEmails emails) {
    this.emails = emails;
  }

  /**
   * Every automatic email.
   *
   * @return the emails with their results, and how many guests want offers
   */
  @GetMapping
  @Operation(
      operationId = "listAutomaticEmails",
      summary = "Read the emails a restaurant sends by itself, and what they brought in")
  @ApiResponse(responseCode = "200", description = "OK")
  public AutomaticEmailsResponse listAutomaticEmails() {
    return AutomaticEmailsResponse.of(emails.overview());
  }

  /**
   * Changes one email.
   *
   * @param kind which
   * @param request the email as it should be
   * @param ifMatch the version the owner last read
   * @return the email now
   */
  @PutMapping("/{kind}")
  @Operation(
      operationId = "changeAutomaticEmail",
      summary = "Set up an automatic email, and switch it on or off")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The version, for a change"),
      content = @Content(schema = @Schema(implementation = AutomaticEmailResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description =
          "AUTOMATIC_EMAIL_NEEDS_OFFER, AUTOMATIC_EMAIL_DISH_NOT_FOUND or AUTOMATIC_EMAIL_INVALID",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<AutomaticEmailResponse> changeAutomaticEmail(
      @PathVariable EmailKind kind,
      @Valid @RequestBody AutomaticEmailRequest request,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    EmailView changed = emails.change(kind, IfMatch.require(ifMatch), request.draft());
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(changed.version()).formattedTag())
        .body(AutomaticEmailResponse.of(changed));
  }

  /**
   * An email as a guest would get it, without saving or sending it.
   *
   * @param kind which
   * @param request the email as it stands on the screen
   * @return the email
   */
  @PostMapping("/{kind}/preview")
  @Operation(
      operationId = "previewAutomaticEmail",
      summary = "See an automatic email as a guest would get it")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "422",
      description = "AUTOMATIC_EMAIL_INVALID or AUTOMATIC_EMAIL_NEEDS_LOCATION",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public EmailPreviewResponse previewAutomaticEmail(
      @PathVariable EmailKind kind, @Valid @RequestBody AutomaticEmailRequest request) {
    return EmailPreviewResponse.of(emails.preview(kind, request.draft()));
  }

  /**
   * Sends an email to the owner who asks.
   *
   * @param kind which
   * @param request the email as it stands on the screen
   * @param accessToken the signed-in owner
   * @return where it went
   */
  @PostMapping("/{kind}/test-emails")
  @Operation(
      operationId = "sendAutomaticEmailTest",
      summary = "Send an automatic email to yourself, as a guest would get it",
      description = "Its code is an example and works nowhere.")
  @ApiResponse(responseCode = "200", description = "The mail server took it")
  @ApiResponse(
      responseCode = "422",
      description =
          "AUTOMATIC_EMAIL_INVALID, AUTOMATIC_EMAIL_NEEDS_LOCATION or why the mail server refused",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public TestSentResponse sendAutomaticEmailTest(
      @PathVariable EmailKind kind,
      @Valid @RequestBody AutomaticEmailRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    return new TestSentResponse(
        emails.test(kind, request.draft(), UUID.fromString(accessToken.getSubject())));
  }

  /**
   * An automatic email as its owner writes it.
   *
   * @param enabled whether it goes out
   * @param subject the subject line
   * @param message the restaurant's own words; line breaks are kept
   * @param offer what a guest gets
   * @param percentOff the share off, for {@code PERCENT_OFF}
   * @param amountOff the amount off, for {@code AMOUNT_OFF}
   * @param freeItemId the dish, for {@code FREE_DISH}
   * @param minimumOrder the smallest order the code works on; any order when left out
   * @param validDays the days the code works: from the email on, or after the birthday
   * @param afterCount {@code WIN_BACK}: 30, 45, 60 or 90 days without an order; {@code BIRTHDAY}: 1
   *     to 30 days before it; {@code THANK_YOU}: every 2 to 50 orders; {@code WELCOME}: always 1
   * @param remind whether guests are reminded 3 days before an unused code ends
   * @param includePast {@code WIN_BACK} only: whether guests who were gone before it was switched
   *     on get it too, up to six months back and at most 50 a day
   */
  public record AutomaticEmailRequest(
      @NotNull Boolean enabled,
      @NotBlank @Size(max = 150) @Pattern(regexp = "[^\\p{Cntrl}]*") String subject,
      @NotBlank @Size(max = 1000) String message,
      @NotNull EmailOffer.Type offer,
      @Schema(type = "string") @Digits(integer = 3, fraction = 2) BigDecimal percentOff,
      @Schema(type = "string") @Digits(integer = 5, fraction = 2) BigDecimal amountOff,
      UUID freeItemId,
      @Schema(type = "string") @Digits(integer = 5, fraction = 2) BigDecimal minimumOrder,
      @NotNull @Min(1) @Max(365) Integer validDays,
      @NotNull @Min(1) @Max(365) Integer afterCount,
      Boolean remind,
      Boolean includePast) {

    EmailDraft draft() {
      return new EmailDraft(
          enabled,
          subject,
          message,
          new EmailTerms(
              new EmailOffer(offer, percentOff, amountOff, freeItemId),
              minimumOrder,
              validDays,
              afterCount),
          Boolean.TRUE.equals(remind),
          Boolean.TRUE.equals(includePast));
    }
  }

  /**
   * The emails of a restaurant.
   *
   * @param readers how many guests want offers by email
   * @param guestEmailsOff whether every open location has its emails to guests switched off, which
   *     stops these too
   * @param emails every automatic email
   */
  public record AutomaticEmailsResponse(
      long readers, boolean guestEmailsOff, List<AutomaticEmailResponse> emails) {

    static AutomaticEmailsResponse of(Overview overview) {
      return new AutomaticEmailsResponse(
          overview.readers(),
          overview.guestEmailsOff(),
          overview.emails().stream().map(AutomaticEmailResponse::of).toList());
    }
  }

  /**
   * One automatic email. See the request for what each part means.
   *
   * @param kind which email
   * @param enabled whether it goes out
   * @param enabledAt since when it was last switched on
   * @param subject the subject line
   * @param message the restaurant's own words
   * @param offer what a guest gets
   * @param percentOff the share off
   * @param amountOff the amount off
   * @param freeItemId the free dish
   * @param minimumOrder the smallest order the code works on
   * @param validDays the days the code works
   * @param afterCount the days or orders it waits for
   * @param remind whether guests are reminded of an unused code
   * @param includePast whether a win-back goes to guests who were gone before
   * @param dishGone whether the free dish left the menu, which holds the email back
   * @param sent how many went out
   * @param codesUsed how many of their codes an order used
   * @param sales what those orders came to, refunds taken off, one amount a currency
   * @param version the version, which a change sends in {@code If-Match}
   */
  public record AutomaticEmailResponse(
      EmailKind kind,
      boolean enabled,
      Instant enabledAt,
      String subject,
      String message,
      EmailOffer.Type offer,
      BigDecimal percentOff,
      BigDecimal amountOff,
      UUID freeItemId,
      BigDecimal minimumOrder,
      int validDays,
      int afterCount,
      boolean remind,
      boolean includePast,
      boolean dishGone,
      long sent,
      long codesUsed,
      List<Money> sales,
      long version) {
    // skipcq: JAVA-W1035 a record with many fields, not a class of static members

    static AutomaticEmailResponse of(EmailView view) {
      AutomaticEmail email = view.email();
      EmailTerms terms = email.terms();
      return new AutomaticEmailResponse(
          email.getKind(),
          email.isEnabled(),
          email.getEnabledAt().orElse(null),
          email.getSubject(),
          email.getMessage(),
          terms.offer().type(),
          terms.offer().percentOff(),
          terms.offer().amountOff(),
          terms.offer().freeItemId(),
          terms.minimumOrder(),
          terms.validDays(),
          terms.afterCount(),
          email.isRemind(),
          email.isIncludePast(),
          view.dishGone(),
          view.result().sent(),
          view.result().codesUsed(),
          view.result().sales(),
          view.version());
    }
  }

  /**
   * An email as a mail program shows it.
   *
   * @param from the sender's name
   * @param subject the subject line
   * @param html the email as a page, to be shown in a frame that runs no scripts
   * @param text the email without formatting
   */
  public record EmailPreviewResponse(String from, String subject, String html, String text) {

    static EmailPreviewResponse of(Preview preview) {
      return new EmailPreviewResponse(
          preview.from(), preview.subject(), preview.html(), preview.text());
    }
  }

  /**
   * Where a test went.
   *
   * @param sentTo the owner's address
   */
  public record TestSentResponse(@Schema(example = "owner@example.com") String sentTo) {}
}
