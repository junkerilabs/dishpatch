package dev.manish.dishpatch.identity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The active platform operators, for modules that must tell Dishpatch about something, such as a
 * restaurant asking for a design change (KAN-312).
 */
public interface OperatorContacts {

  /**
   * The ids of the active operators, whatever their role.
   *
   * @return the ids, in no particular order
   */
  List<UUID> activeOperatorIds();

  /**
   * One operator's contact details, read when the message is built.
   *
   * @param operatorId the operator
   * @return the details, or empty when the operator is gone or disabled
   */
  Optional<OperatorContact> activeOperator(UUID operatorId);

  /**
   * Where to reach an operator.
   *
   * @param email the sign-in email
   * @param name the name to greet them by
   */
  record OperatorContact(String email, String name) {

    /** Leaves the address and the name out, which are personal data. */
    @Override
    public String toString() {
      return "OperatorContact[]";
    }
  }
}
