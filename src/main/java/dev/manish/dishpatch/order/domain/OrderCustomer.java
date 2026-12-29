package dev.manish.dishpatch.order.domain;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Who an order is for: a signed-in customer, a guest who left contact details (KAN-208), or someone
 * at the counter or on the phone, who gives staff what they like (KAN-367).
 */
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

  /**
   * Someone whose order staff take.
   *
   * @param name the name to call out; empty for none
   * @param email where the receipt goes, stored in lower case; empty for none
   * @param phone the phone number in E.164 form; empty for none
   */
  record WalkIn(Optional<String> name, Optional<String> email, Optional<String> phone)
      implements OrderCustomer {

    /** Trims the name and lower-cases the email. */
    public WalkIn {
      name = name.map(String::strip).filter(text -> !text.isEmpty());
      email = email.map(text -> text.strip().toLowerCase(Locale.ROOT));
      Objects.requireNonNull(phone, "phone");
    }
  }
}
