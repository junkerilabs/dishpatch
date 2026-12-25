package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.CustomerAddress;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Reads and saves customers' saved addresses in the current tenant. */
public interface CustomerAddressRepository extends Repository<CustomerAddress, UUID> {

  /**
   * Saves a new or changed address and writes it now.
   *
   * @param address the address
   * @return the saved address with its new version
   */
  CustomerAddress saveAndFlush(CustomerAddress address);

  /**
   * One of a customer's addresses.
   *
   * @param id the address id
   * @param userId the customer, so nobody reads another customer's address
   * @return the address, or empty when the customer has no such address
   */
  Optional<CustomerAddress> findByIdAndUserId(UUID id, UUID userId);

  /**
   * A page of a customer's addresses.
   *
   * @param userId the customer
   * @param pageable the page and sort
   * @return the page
   */
  Page<CustomerAddress> findByUserId(UUID userId, Pageable pageable);

  /**
   * How many addresses a customer has saved.
   *
   * @param userId the customer
   * @return the count
   */
  long countByUserId(UUID userId);

  /**
   * Whether the customer has a default address.
   *
   * @param userId the customer
   * @return true when one of their addresses is the default
   */
  boolean existsByUserIdAndDefaultAddressTrue(UUID userId);

  /**
   * Stops every address of a customer being the default, before another one becomes it, so the
   * one-default index never sees two.
   *
   * @param userId the customer
   * @return the number of addresses changed
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      """
      update CustomerAddress a set a.defaultAddress = false, a.version = a.version + 1
      where a.userId = :userId and a.defaultAddress = true
      """)
  int clearDefault(@Param("userId") UUID userId);

  /**
   * Removes an address.
   *
   * @param address the address
   */
  void delete(CustomerAddress address);
}
