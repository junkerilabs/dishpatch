package dev.manish.dishpatch.shared.error;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;

class PlatformErrorCodeTest {

  @ParameterizedTest
  @CsvSource({
    "400, MALFORMED_REQUEST",
    "403, ACCESS_DENIED",
    "404, NOT_FOUND",
    "405, METHOD_NOT_ALLOWED",
    "406, NOT_ACCEPTABLE",
    "413, PAYLOAD_TOO_LARGE",
    "415, UNSUPPORTED_MEDIA_TYPE",
    "503, SERVICE_UNAVAILABLE",
    "409, REQUEST_REJECTED",
    "429, REQUEST_REJECTED",
    "500, INTERNAL_ERROR",
    "502, INTERNAL_ERROR"
  })
  void forStatus_mapsSpringStatusesToCodes(int status, PlatformErrorCode expected) {
    assertThat(PlatformErrorCode.forStatus(HttpStatusCode.valueOf(status))).isEqualTo(expected);
  }

  @Test
  void toProblem_setsTheAdrMembers() {
    ProblemDetail problem = PlatformErrorCode.PAYLOAD_TOO_LARGE.toProblem("Too big.");

    assertThat(problem.getStatus()).isEqualTo(413);
    assertThat(problem.getTitle()).isEqualTo("Payload too large");
    assertThat(problem.getDetail()).isEqualTo("Too big.");
    assertThat(problem.getType()).isEqualTo(URI.create("/problems/payload-too-large"));
    assertThat(problem.getProperties()).containsEntry(ErrorCode.PROPERTY, "PAYLOAD_TOO_LARGE");
  }
}
