package dev.manish.dishpatch.loyalty;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** What other modules may show staff about customers in the loyalty program (KAN-318). */
public interface LoyaltyMembers {

  /**
   * The points and tier of customers who are in the program.
   *
   * @param userIds the customers' accounts
   * @return the members among them, by account; those who never joined or have left are absent
   */
  Map<UUID, Standing> standings(Collection<UUID> userIds);

  /**
   * A member's place in the program.
   *
   * @param points the points they can spend
   * @param tier their tier's name as of the last tier refresh, or empty while they have none
   */
  record Standing(int points, Optional<String> tier) {}
}
