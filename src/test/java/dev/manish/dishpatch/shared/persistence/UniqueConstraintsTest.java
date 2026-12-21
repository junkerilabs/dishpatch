package dev.manish.dishpatch.shared.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

class UniqueConstraintsTest {

  @Test
  void save_withoutViolation_returnsTheSavedValue() {
    assertThat(UniqueConstraints.save(() -> "saved", "uq_x", IllegalStateException::new))
        .isEqualTo("saved");
  }

  @Test
  void save_violatingTheNamedConstraint_throwsTheDomainError() {
    assertThatThrownBy(() ->
            UniqueConstraints.save(
                () -> {
                  throw new DataIntegrityViolationException("duplicate key uq_x");
                },
                "uq_x",
                () -> new IllegalStateException("taken")))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("taken");
  }

  @Test
  void save_violatingAnotherConstraint_passesTheFailureOn() {
    DataIntegrityViolationException other = new DataIntegrityViolationException("ck_other");

    assertThatThrownBy(() ->
            UniqueConstraints.save(
                () -> {
                  throw other;
                },
                "uq_x",
                IllegalStateException::new))
        .isSameAs(other);
  }
}
