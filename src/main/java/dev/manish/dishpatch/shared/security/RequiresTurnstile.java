package dev.manish.dishpatch.shared.security;

import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.http.MediaType;

/**
 * Puts an endpoint behind a Cloudflare Turnstile bot check ({@link TurnstileInterceptor}). The
 * browser sends the widget's token in the {@value #HEADER} header.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Parameter(
    name = RequiresTurnstile.HEADER,
    in = ParameterIn.HEADER,
    description =
        "The Cloudflare Turnstile widget token, when the endpoint asks for one. A widget that"
            + " sets an action must use the one of its form: sign-up, sign-in, operator-sign-in,"
            + " password-forgot, guest-order, guest-order-lookup, reservation, catering-inquiry,"
            + " contact-message, gift-card or gift-card-balance",
    schema = @Schema(type = "string", maxLength = 2048))
@ApiResponse(
    responseCode = "400",
    description =
        "The request failed validation, or needs a valid Turnstile token"
            + " (TURNSTILE_REQUIRED or TURNSTILE_FAILED)",
    content =
        @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
            schema = @Schema(implementation = ProblemSchema.class)))
@ApiResponse(
    responseCode = "503",
    description = "The bot check could not reach Cloudflare. Try again shortly.",
    content =
        @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
            schema = @Schema(implementation = ProblemSchema.class)))
public @interface RequiresTurnstile {

  /** The request header that carries the widget token. */
  String HEADER = "X-Turnstile-Token";

  /**
   * What the token is for. A token whose widget was given another action is refused, so one made
   * for a contact message can't place an order. A widget given no action is accepted until {@link
   * TurnstileProperties#requireAction()} is on.
   *
   * @return letters, digits, hyphens and underscores, at most 32, as Cloudflare allows
   */
  String action();

  /**
   * When the check runs.
   *
   * @return always, only for guests, or on sign-ins as the settings say
   */
  When value() default When.ALWAYS;

  /** When an endpoint needs a token. */
  enum When {
    /** On every request. */
    ALWAYS,
    /**
     * Once the caller's address has had too many refused sign-ins recently. A refusal is a 401
     * answer from this endpoint. While {@link TurnstileProperties#everySignIn()} is on, on every
     * request (KAN-411).
     */
    AFTER_FAILED_SIGN_INS,
    /**
     * On requests without a signed-in customer, once {@link TurnstileProperties#guestCheckout()} is
     * on. It waits for the storefront to send the token at checkout (KAN-329).
     */
    GUEST_CHECKOUT,
    /**
     * On every request, once {@link TurnstileProperties#operatorSignIn()} is on. It waits for the
     * operator console to send the token (KAN-411).
     */
    OPERATOR_SIGN_IN
  }
}
