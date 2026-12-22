package dev.manish.dishpatch.shared.web;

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
 * Documents a change guarded by {@code If-Match}: the new version in {@code ETag} on success, 412
 * when the resource changed since it was read, and 428 when the header is missing.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@ApiResponse(
    responseCode = "200",
    description = "OK",
    headers = @Header(name = HttpHeaders.ETAG, description = "The new version"))
@ApiResponse(
    responseCode = "412",
    description = "The resource changed since the If-Match version was read",
    content =
        @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
            schema = @Schema(implementation = ProblemSchema.class)))
@ApiResponse(
    responseCode = "428",
    description = "The If-Match header is missing",
    content =
        @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
            schema = @Schema(implementation = ProblemSchema.class)))
public @interface IfMatchResponses {}
