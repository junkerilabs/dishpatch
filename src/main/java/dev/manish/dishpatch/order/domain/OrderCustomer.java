package dev.manish.dishpatch.order.domain;

import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/** Who placed an order: a signed-in customer, or a guest who left contact details (KAN-208). */
public sealed interface OrderCustomer {

  /**
   * A customer with an account.
   *
   * @param userId the customer's user id
   */
  record SignedIn(UUID userId) implements OrderCustomer {

    /** Checks the id. */
    public SignedIn {
      Objects.requireNonNull(userId, "userId");
    }
  }

  /**
   * A guest without an account.
   *
   * @param name the name to call out at pickup
   * @param email where the confirmation goes, stored in lower case
   * @param phone the phone number in E.164 form
   */
  record Guest(String name, String email, String phone) implements OrderCustomer {

    /** Trims the name and lower-cases the email. */
    public Guest {
      name = Objects.requireNonNull(name, "name").strip();
      email = Objects.requireNonNull(email, "email").strip().toLowerCase(Locale.ROOT);
      Objects.requireNonNull(phone, "phone");
    }
  }
}
