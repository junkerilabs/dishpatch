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
    description = "The Cloudflare Turnstile widget token, when the endpoint asks for one",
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
   * When the check runs.
   *
   * @return always, or only after refused sign-ins from the caller's address
   */
  When value() default When.ALWAYS;

  /** When an endpoint needs a token. */
  enum When {
    /** On every request. */
    ALWAYS,
    /**
     * Once the caller's address has had too many refused sign-ins recently. A refusal is a 401
     * answer from this endpoint.
     */
    AFTER_FAILED_SIGN_INS
  }
}
