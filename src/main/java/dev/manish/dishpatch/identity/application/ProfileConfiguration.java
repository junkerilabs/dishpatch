package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the signed-in user's profile (KAN-63). */
@Configuration(proxyBeanMethods = false)
class ProfileConfiguration {

  /**
   * Reads and changes the signed-in user's profile.
   *
   * @param users the user table
   * @return the use cases
   */
  @Bean
  Profiles profiles(UserRepository users) {
    return new Profiles(users);
  }
}
