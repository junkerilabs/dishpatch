package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.CustomerAddress;
import dev.manish.dishpatch.identity.domain.CustomerAddress.AddressDetails;
import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.CustomerAddressRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.annotation.Transactional;

/**
 * A signed-in customer's saved addresses (KAN-72). Every read and change is limited to the
 * customer's own addresses, so another customer's address answers 404. A customer's first address
 * becomes the default; making another the default takes the mark off the old one.
 */
public class CustomerAddresses {

  /** The most addresses one customer may save (KAN-277). */
  static final int MAX_ADDRESSES = 50;

  private final CustomerAddressRepository addresses;
  private final UserRepository users;

  /**
   * Creates the use cases.
   *
   * @param addresses the address table
   * @param users the accounts, to check the customer still has an active one
   */
  public CustomerAddresses(CustomerAddressRepository addresses, UserRepository users) {
    this.addresses = addresses;
    this.users = users;
  }

  /**
   * A page of the customer's addresses.
   *
   * @param userId the customer
   * @param pageable the page, already checked against the sort allow-list
   * @return the addresses
   */
  @Transactional(readOnly = true)
  public Page<SavedAddress> list(UUID userId, Pageable pageable) {
    return addresses.findByUserId(userId, pageable).map(SavedAddress::of);
  }

  /**
   * One of the customer's addresses.
   *
   * @param userId the customer
   * @param id the address id
   * @return the address
   */
  @Transactional(readOnly = true)
  public SavedAddress get(UUID userId, UUID id) {
    return SavedAddress.of(load(userId, id));
  }

  /**
   * Saves a new address.
   *
   * @param userId the customer
   * @param details what the customer typed
   * @param makeDefault whether it should be the default; the first address always is
   * @return the saved address
   * @throws DomainException with {@link IdentityErrorCode#INVALID_CREDENTIALS} when the account is
   *     gone or no longer active, so the customer signs in again, or {@link
   *     IdentityErrorCode#ADDRESS_LIMIT_REACHED} when they already saved the most they may
   */
  @Transactional
  public SavedAddress create(UUID userId, AddressDetails details, boolean makeDefault) {
    // One customer's changes run one after another, so two at once can't both pass the limit or
    // both become the default.
    users.lockById(userId);
    if (users.findByIdAndStatus(userId, UserStatus.ACTIVE).isEmpty()) {
      throw new DomainException(
          IdentityErrorCode.INVALID_CREDENTIALS, "Sign in again to continue.");
    }
    if (addresses.countByUserId(userId) >= MAX_ADDRESSES) {
      throw new DomainException(
          IdentityErrorCode.ADDRESS_LIMIT_REACHED,
          "You have %d saved addresses, the most you may; remove one first."
              .formatted(MAX_ADDRESSES));
    }
    boolean isDefault = makeDefault || !addresses.existsByUserIdAndDefaultAddressTrue(userId);
    if (isDefault) {
      addresses.clearDefault(userId);
    }
    CustomerAddress address = new CustomerAddress(userId, details);
    address.markDefault(isDefault);
    return SavedAddress.of(addresses.saveAndFlush(address));
  }

  /**
   * Replaces an address.
   *
   * @param userId the customer
   * @param id the address id
   * @param precondition the version the customer read
   * @param details the new details
   * @param makeDefault whether it should be the default; the default stays one until another
   *     address takes the mark
   * @return the address after the change
   */
  @Transactional
  public SavedAddress update(
      UUID userId, UUID id, IfMatch precondition, AddressDetails details, boolean makeDefault) {
    users.lockById(userId);
    CustomerAddress address = load(userId, id);
    precondition.check(address.getVersion());
    if (makeDefault && !address.isDefault()) {
      addresses.clearDefault(userId);
      address = load(userId, id);
      address.markDefault(true);
    }
    address.change(details);
    return SavedAddress.of(addresses.saveAndFlush(address));
  }

  /**
   * Removes an address. Removing the default leaves the customer with no default until they pick
   * one or save a new address.
   *
   * @param userId the customer
   * @param id the address id
   */
  @Transactional
  public void delete(UUID userId, UUID id) {
    addresses.delete(load(userId, id));
  }

  private CustomerAddress load(UUID userId, UUID id) {
    return addresses
        .findByIdAndUserId(id, userId)
        .orElseThrow(
            () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No address %s".formatted(id)));
  }

  /**
   * An address as its owner sees it.
   *
   * @param id the address id
   * @param details what the customer typed
   * @param isDefault whether checkout suggests it first
   * @param latitude degrees north, or null until geocoded
   * @param longitude degrees east, or null until geocoded
   * @param version the optimistic-lock version, for the {@code ETag}
   */
  public record SavedAddress(
      UUID id,
      AddressDetails details,
      boolean isDefault,
      BigDecimal latitude,
      BigDecimal longitude,
      long version) {

    static SavedAddress of(CustomerAddress address) {
      return new SavedAddress(
          address.getId(),
          address.getDetails(),
          address.isDefault(),
          address.getPoint().map(point -> BigDecimal.valueOf(point.getY())).orElse(null),
          address.getPoint().map(point -> BigDecimal.valueOf(point.getX())).orElse(null),
          address.getVersion());
    }
  }
}
