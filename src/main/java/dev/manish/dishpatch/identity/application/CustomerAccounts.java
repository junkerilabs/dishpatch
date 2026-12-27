package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.AccountRows;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import dev.manish.dishpatch.shared.privacy.CustomerRecords;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import dev.manish.dishpatch.shared.security.SecurityErrorCode;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * A signed-in customer's copy of their data, and the deletion of their account (KAN-69). Both reach
 * into every module that keeps personal data, through {@link CustomerRecords}.
 *
 * <p>Deletion takes effect at once and can't be undone, so it asks for the password again. It keeps
 * what the restaurant's accounts need: orders, payments, refunds and the points ledger stay,
 * without a name, contact details, street or anything the customer wrote. The security log also
 * stays, as it always does; it names people by id only.
 */
@Service
public class CustomerAccounts {

  private final UserRepository users;
  private final AccountRows rows;
  private final StaffAuthenticators authenticators;
  private final List<CustomerRecords> modules;
  private final PasswordEncoder passwordEncoder;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param users the user table
   * @param rows the account's addresses and email changes
   * @param authenticators the account's second sign-in step, from a time the person was staff
   * @param modules every other module's records about customers
   * @param passwordEncoder checks the password
   * @param events records an export in the audit log
   * @param clock the time of the export or deletion
   */
  CustomerAccounts(
      UserRepository users,
      AccountRows rows,
      StaffAuthenticators authenticators,
      List<CustomerRecords> modules,
      PasswordEncoder passwordEncoder,
      ApplicationEventPublisher events,
      Clock clock) {
    this.users = users;
    this.rows = rows;
    this.authenticators = authenticators;
    this.modules = List.copyOf(modules);
    this.passwordEncoder = passwordEncoder;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Everything the restaurant holds about the customer.
   *
   * @param userId the signed-in customer, who proved they own the email
   * @return the records by section
   * @throws DomainException with {@link IdentityErrorCode#INVALID_CREDENTIALS} when the account is
   *     gone or disabled, or {@link SecurityErrorCode#EMAIL_NOT_VERIFIED}
   */
  @Transactional
  public Export export(UUID userId) {
    User user = provenOwner(userId);
    Map<String, List<?>> sections = new LinkedHashMap<>();
    sections.put("account", List.of(AccountRecord.of(user)));
    sections.put("addresses", rows.addresses(userId));
    sections.put("emailChanges", rows.emailChanges(userId));
    sections.put("passkeys", rows.passkeys(userId));
    CustomerIdentity customer = new CustomerIdentity(userId, user.getEmail());
    modules.forEach(module -> sections.putAll(module.export(customer)));
    events.publishEvent(AuditEvent.onUser("ACCOUNT_DATA_EXPORTED", userId));
    return new Export(clock.instant(), sections);
  }

  /**
   * Deletes the customer's account and erases their personal data in every module, or changes
   * nothing when one of them can't let the account go yet.
   *
   * @param userId the signed-in customer
   * @param currentPassword the password they sign in with
   * @throws DomainException with {@link IdentityErrorCode#CURRENT_PASSWORD_INCORRECT}, {@link
   *     IdentityErrorCode#STAFF_ACCOUNT_NOT_DELETABLE}, {@link
   *     IdentityErrorCode#INVALID_CREDENTIALS} when the account is gone or disabled, or a module's
   *     own refusal, such as an order still on its way
   */
  @Transactional
  public void delete(UUID userId, String currentPassword) {
    // Before the user is read, so a second request for the same account finds it deleted.
    users.lockById(userId);
    User user = provenOwner(userId);
    if (!passwordEncoder.matches(currentPassword, user.getPasswordHash())) {
      throw new DomainException(
          IdentityErrorCode.CURRENT_PASSWORD_INCORRECT, "The current password is incorrect.");
    }
    if (user.getStaffRole().isPresent()) {
      throw new DomainException(
          IdentityErrorCode.STAFF_ACCOUNT_NOT_DELETABLE,
          "This account also works for the restaurant. Ask an owner to remove its access first.");
    }
    CustomerIdentity customer = new CustomerIdentity(userId, user.getEmail());
    modules.forEach(module -> module.erase(customer));
    rows.delete(userId);
    authenticators.remove(userId);
    user.erase(customer, passwordEncoder.encode(OpaqueTokens.generate()), clock.instant());
    users.saveAndFlush(user);
  }

  // Guest records are matched by email, so only someone who proved the address is theirs gets them.
  // The token says so too; the account is asked again because of what is at stake.
  private User provenOwner(UUID userId) {
    User user =
        users
            .findByIdAndStatus(userId, UserStatus.ACTIVE)
            .orElseThrow(() ->
                new DomainException(
                    IdentityErrorCode.INVALID_CREDENTIALS, "Sign in again to continue."));
    if (user.getEmailVerifiedAt().isEmpty()) {
      throw new DomainException(
          SecurityErrorCode.EMAIL_NOT_VERIFIED, "Confirm your email address first.");
    }
    return user;
  }

  /**
   * A customer's data.
   *
   * @param exportedAt when it was read
   * @param sections the records by section
   */
  public record Export(Instant exportedAt, Map<String, List<?>> sections) {}

  /**
   * The account itself, as the export shows it.
   *
   * @param email the sign-in email
   * @param emailVerifiedAt when they confirmed it
   * @param name the name people read
   * @param phone the phone number, or {@code null}
   * @param createdAt when they signed up
   */
  record AccountRecord(
      String email, Instant emailVerifiedAt, String name, String phone, Instant createdAt) {

    static AccountRecord of(User user) {
      return new AccountRecord(
          user.getEmail(),
          user.getEmailVerifiedAt().orElse(null),
          user.getName(),
          user.getPhone().orElse(null),
          user.getCreatedAt());
    }
  }
}
