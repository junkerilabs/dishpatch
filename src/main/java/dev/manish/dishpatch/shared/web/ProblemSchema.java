package dev.manish.dishpatch.shared.web;

import dev.manish.dishpatch.shared.web.GlobalExceptionHandler.InvalidValue;
import io.swagger.v3.oas.annotations.media.Schema;
import java.net.URI;
import java.util.List;

/**
 * The shape of every error response (ADR 0012), for the OpenAPI document only. Responses are
 * written from Spring's {@link org.springframework.http.ProblemDetail}, whose extra members are a
 * map that springdoc cannot describe, so this record names them for API clients. Endpoints refer to
 * it in their own {@code @ApiResponse} for the errors they can return.
 *
 * @param type the problem type, {@code /problems/} followed by the code in kebab case
 * @param title a short summary of the problem type
 * @param status the HTTP status code
 * @param detail what went wrong with this request, for people to read
 * @param instance the request path
 * @param code the stable error code clients branch on
 * @param requestId the correlation id to quote when reporting a problem
 * @param errors each invalid value, on validation problems only
 */
@Schema(name = "Problem", description = "RFC 9457 problem details with the API's own members.")
public record ProblemSchema(
    @Schema(example = "/problems/validation-failed") URI type,
    @Schema(example = "Validation failed") String title,
    @Schema(example = "400") int status,
    @Schema(example = "One or more values are invalid.") String detail,
    @Schema(example = "/api/v1/orders") URI instance,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "VALIDATION_FAILED") String code,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String requestId,
    List<InvalidValue> errors) {}
