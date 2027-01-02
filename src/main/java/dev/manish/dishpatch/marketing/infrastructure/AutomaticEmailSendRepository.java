package dev.manish.dishpatch.marketing.infrastructure;

import dev.manish.dishpatch.marketing.domain.AutomaticEmailSend;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** What the bound restaurant's automatic emails sent. */
public interface AutomaticEmailSendRepository extends Repository<AutomaticEmailSend, UUID> {

  /**
   * Saves a send.
   *
   * @param send the send
   * @return the saved row
   */
  AutomaticEmailSend save(AutomaticEmailSend send);

  /**
   * Saves a send and writes it at once.
   *
   * @param send the send
   * @return the saved row
   */
  AutomaticEmailSend saveAndFlush(AutomaticEmailSend send);

  /**
   * Finds a send.
   *
   * @param id its id
   * @return the send, or empty
   */
  Optional<AutomaticEmailSend> findById(UUID id);
}
