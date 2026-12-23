package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsPasswordService;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Loads the account a sign-in names from the request's tenant, and saves a stronger hash when
 * Spring Security rehashes a password at sign-in. Not a Spring bean: only the sign-in
 * authentication manager uses it, so Spring Boot builds no default authentication around it.
 */
public class SignInAccounts implements UserDetailsService, UserDetailsPasswordService {

  private final UserRepository users;
  private final Clock clock;
  private final TransactionTemplate transactions;

  /**
   * The accounts of the request's tenant.
   *
   * @param users the user table
   * @param clock the time a lock is compared with
   * @param transactions runs the password upgrade in one transaction
   */
  public SignInAccounts(UserRepository users, Clock clock, TransactionTemplate transactions) {
    this.users = Objects.requireNonNull(users, "users");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.transactions = Objects.requireNonNull(transactions, "transactions");
  }

  @Override
  public UserDetails loadUserByUsername(String email) {
    return users
        .findByEmail(User.normalizeEmail(email))
        .map(this::toSignInUser)
        .orElseThrow(() -> new UsernameNotFoundException("No such account in this tenant"));
  }

  /**
   * Loads an account of the request's tenant by id, for a refresh.
   *
   * @param id the user id
   * @return the account with its roles and status as of now, or empty when it no longer exists
   */
  public Optional<SignInUser> loadById(UUID id) {
    return users.findWithRolesById(id).map(this::toSignInUser);
  }

  @Override
  public UserDetails updatePassword(UserDetails user, String newPassword) {
    SignInUser signIn = (SignInUser) user;
    return transactions.execute(status -> {
      User account = users.findById(signIn.getId()).orElseThrow();
      account.rehashPassword(newPassword);
      return toSignInUser(users.save(account));
    });
  }

  /**
   * The sign-in view of a stored user, which belongs to the tenant bound for this sign-in.
   *
   * @param user the stored user
   * @return the account with its lock and status as of now
   */
  private SignInUser toSignInUser(User user) {
    return new SignInUser(
        user.getId(),
        TenantContext.require(),
        user.getEmail(),
        user.getPasswordHash(),
        user.getStatus() == UserStatus.ACTIVE,
        user.isLockedAt(clock.instant()),
        user.getEmailVerifiedAt().isPresent(),
        user.getRoles(),
        user.getTokenVersion());
  }
}
