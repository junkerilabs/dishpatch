package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.application.Profiles.Changes;
import dev.manish.dishpatch.identity.application.Profiles.Profile;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What an operator inside a restaurant does with a customer's account there (KAN-355): reads and
 * corrects the name and phone, and has a password link sent to the customer's own address. The
 * operator never sees or sets a password, and can't change the email a customer signs in with,
 * since whoever holds that address can take the account over. Accounts of the restaurant's staff
 * count as missing.
 */
@Service
public class CustomerCare {

  private final CustomerAccounts accounts;
  private final Profiles profiles;
  private final PasswordResets passwordResets;

  /**
   * Creates the use cases.
   *
   * @param accounts finds the customer
   * @param profiles reads and changes the account
   * @param passwordResets emails the link
   */
  CustomerCare(CustomerAccounts accounts, Profiles profiles, PasswordResets passwordResets) {
    this.accounts = accounts;
    this.profiles = profiles;
    this.passwordResets = passwordResets;
  }

  /**
   * Reads a customer's account.
   *
   * @param userId the customer
   * @return the account
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@code NOT_FOUND} when no active
   *     customer has that id
   */
  @Transactional(readOnly = true)
  public Profile get(UUID userId) {
    return Profile.of(accounts.customer(userId));
  }

  /**
   * Corrects a customer's name or phone.
   *
   * @param userId the customer
   * @param precondition the version the caller read
   * @param changes what to change
   * @return the account after the change
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@code NOT_FOUND} when no active
   *     customer has that id, or a precondition code when the version is stale
   */
  @Transactional
  public Profile update(UUID userId, IfMatch precondition, Changes changes) {
    accounts.customer(userId);
    return profiles.update(userId, precondition, changes);
  }

  /**
   * Emails the customer a link to choose a new password, as asking for one at sign-in does. After
   * too many in an hour nothing is sent.
   *
   * @param userId the customer
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@code NOT_FOUND} when no active
   *     customer has that id
   */
  @Transactional
  public void sendPasswordReset(UUID userId) {
    passwordResets.requestReset(accounts.customer(userId).getEmail());
  }
}
