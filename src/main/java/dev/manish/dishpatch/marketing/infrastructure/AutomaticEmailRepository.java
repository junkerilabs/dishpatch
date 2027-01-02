package dev.manish.dishpatch.marketing.infrastructure;

import dev.manish.dishpatch.marketing.domain.AutomaticEmail;
import dev.manish.dishpatch.marketing.domain.EmailKind;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** The automatic emails that the bound restaurant's owner set up. */
public interface AutomaticEmailRepository extends Repository<AutomaticEmail, UUID> {

  /**
   * Saves an email and writes it at once, so a clash with another first change shows here.
   *
   * @param email the email
   * @return the saved row
   */
  AutomaticEmail saveAndFlush(AutomaticEmail email);

  /**
   * Finds one email.
   *
   * @param kind which
   * @return the email, or empty while the owner never changed it
   */
  Optional<AutomaticEmail> findByKind(EmailKind kind);

  /**
   * Every email the owner changed.
   *
   * @return the emails, one a kind at most
   */
  @BoundedResult("one row for each kind of email")
  List<AutomaticEmail> findAll();
}
