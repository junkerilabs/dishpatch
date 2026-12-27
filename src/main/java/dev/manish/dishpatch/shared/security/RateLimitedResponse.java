package dev.manish.dishpatch.shared.security;

import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

/**
 * Lists the 429 answer of an endpoint with a rate limit policy ({@link RateLimitFilter}) in the
 * OpenAPI document. Listing any response replaces the one springdoc infers, so the endpoint lists
 * its success response too.
 */
@Documented
@Target({ElementType.METHOD, ElementType.ANNOTATION_TYPE})
@Retention(RetentionPolicy.RUNTIME)
@ApiResponse(
    responseCode = "429",
    description = "Too many attempts from this address. Try again after Retry-After seconds.",
    headers = @Header(name = HttpHeaders.RETRY_AFTER, schema = @Schema(type = "integer")),
    content =
        @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
            schema = @Schema(implementation = ProblemSchema.class)))
public @interface RateLimitedResponse {}
