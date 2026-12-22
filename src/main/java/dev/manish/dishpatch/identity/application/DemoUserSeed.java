package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.seed.DemoSeed;
import dev.manish.dishpatch.shared.seed.DemoSeedConfiguration;
import dev.manish.dishpatch.shared.seed.DemoSeedProperties;
import dev.manish.dishpatch.shared.seed.DemoSeedStep;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The demo seed's users (KAN-27): one per role, all signing in with {@code
 * DISHPATCH_SEED_PASSWORD}. The manager and the staff member work at the demo location.
 */
@Component
@Profile(DemoSeedConfiguration.PROFILE)
@Order(300)
public class DemoUserSeed implements DemoSeedStep {

  /** The demo users, at a reserved example domain. */
  public static final List<DemoUser> USERS =
      List.of(
          new DemoUser("owner@demo.example", "Demo Owner", Role.OWNER),
          new DemoUser("manager@demo.example", "Demo Manager", Role.MANAGER),
          new DemoUser("staff@demo.example", "Demo Staff", Role.STAFF),
          new DemoUser("customer@demo.example", "Demo Customer", Role.CUSTOMER));

  private static final Logger LOG = LoggerFactory.getLogger(DemoUserSeed.class);

  private final UserRepository users;
  private final StaffLocations staffLocations;
  private final PasswordPolicy passwordPolicy;
  private final PasswordEncoder passwordEncoder;
  private final DemoSeedProperties properties;

  /**
   * Creates the step.
   *
   * @param users the user table
   * @param staffLocations gives the manager and the staff member the demo location
   * @param passwordPolicy the rules the demo password must meet
   * @param passwordEncoder hashes the demo password
   * @param properties holds the demo password
   */
  public DemoUserSeed(
      UserRepository users,
      StaffLocations staffLocations,
      PasswordPolicy passwordPolicy,
      PasswordEncoder passwordEncoder,
      DemoSeedProperties properties) {
    this.users = users;
    this.staffLocations = staffLocations;
    this.passwordPolicy = passwordPolicy;
    this.passwordEncoder = passwordEncoder;
    this.properties = properties;
  }

  @Override
  @Transactional
  public DemoSeed seed(DemoSeed demo) {
    if (demo.locationId() == null) {
      throw new IllegalStateException("The demo user step ran before the location step");
    }
    UUID ownerId = null;
    String passwordHash = null;
    for (DemoUser demoUser : USERS) {
      User user = users.findByEmail(demoUser.email()).orElse(null);
      if (user == null) {
        if (passwordHash == null) {
          passwordPolicy.check(properties.password());
          passwordHash = passwordEncoder.encode(properties.password());
        }
        user =
            users.saveAndFlush(
                new User(demoUser.email(), passwordHash, demoUser.name(), demoUser.role()));
        LOG.info("Created demo {} {}", demoUser.role(), demoUser.email());
      } else {
        LOG.info("Demo {} {} already exists; keeping it", demoUser.role(), demoUser.email());
      }
      if (demoUser.role() == Role.OWNER) {
        ownerId = user.getId();
      } else if (demoUser.role().isStaff()) {
        staffLocations.assign(user.getId(), demo.locationId());
      }
    }
    return demo.withOwnerId(ownerId);
  }

  /**
   * One demo account.
   *
   * @param email the sign-in email
   * @param name the name people read
   * @param role the account's role
   */
  public record DemoUser(String email, String name, Role role) {}
}
