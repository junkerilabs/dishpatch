package dev.manish.dishpatch.shared.error;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DomainExceptionTest {

  @Test
  void carriesItsCodeStatusAndProblemBody() {
    DomainException exception = new DomainException(PlatformErrorCode.NOT_FOUND, "No such menu.");

    assertThat(exception.code()).isEqualTo(PlatformErrorCode.NOT_FOUND);
    assertThat(exception.getStatusCode().value()).isEqualTo(404);
    assertThat(exception.getBody().getDetail()).isEqualTo("No such menu.");
    assertThat(exception.getBody().getProperties()).containsEntry(ErrorCode.PROPERTY, "NOT_FOUND");
  }
}
