package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.http.MediaType;

/** Lists why an outside program's request can't be answered (KAN-372) in the OpenAPI document. */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@ApiResponse(
    responseCode = "409",
    description = "PROGRAM_ACCESS_OFF: an owner has to turn on outside programs first",
    content =
        @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
            schema = @Schema(implementation = ProblemSchema.class)))
@ApiResponse(
    responseCode = "422",
    description =
        "INVALID_PROGRAM_REQUEST: the request can't be approved. Don't send the person anywhere;"
            + " its return address may not be the program's.",
    content =
        @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
            schema = @Schema(implementation = ProblemSchema.class)))
@ApiResponse(
    responseCode = "503",
    description = "PROGRAM_ACCESS_NOT_AVAILABLE: this installation has no approval page",
    content =
        @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
            schema = @Schema(implementation = ProblemSchema.class)))
@interface ProgramProblems {}
