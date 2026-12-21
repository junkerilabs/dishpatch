package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.infrastructure.CustomerAddressRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires customers' saved addresses (KAN-72). */
@Configuration(proxyBeanMethods = false)
class CustomerAddressConfiguration {

  /**
   * A signed-in customer's saved addresses.
   *
   * @param addresses the address table
   * @param users the accounts
   * @return the use cases
   */
  @Bean
  CustomerAddresses customerAddresses(CustomerAddressRepository addresses, UserRepository users) {
    return new CustomerAddresses(addresses, users);
  }
}
