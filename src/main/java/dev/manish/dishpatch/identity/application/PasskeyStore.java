package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserPasskey;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.UserPasskeyRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import java.nio.ByteBuffer;
import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.security.web.webauthn.api.AuthenticatorTransport;
import org.springframework.security.web.webauthn.api.Bytes;
import org.springframework.security.web.webauthn.api.CredentialRecord;
import org.springframework.security.web.webauthn.api.ImmutableCredentialRecord;
import org.springframework.security.web.webauthn.api.ImmutablePublicKeyCose;
import org.springframework.security.web.webauthn.api.ImmutablePublicKeyCredentialUserEntity;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialType;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialUserEntity;
import org.springframework.security.web.webauthn.management.PublicKeyCredentialUserEntityRepository;
import org.springframework.security.web.webauthn.management.UserCredentialRepository;

/**
 * Lets Spring Security's passkey support read and save passkeys of the current restaurant
 * (KAN-190). Spring Security's own JDBC repositories know no tenant, so they would let one
 * restaurant's passkey sign in at another; these go through the tenant-filtered repositories.
 */
final class PasskeyStore {

  private final UserRepository users;
  private final UserPasskeyRepository passkeys;
  private final Clock clock;

  /**
   * Creates the store.
   *
   * @param users the user table
   * @param passkeys the passkey table
   * @param clock the time a passkey is used
   */
  PasskeyStore(UserRepository users, UserPasskeyRepository passkeys, Clock clock) {
    this.users = users;
    this.passkeys = passkeys;
    this.clock = clock;
  }

  /**
   * The people passkeys belong to. The handle a device stores is the user id, which says nothing
   * about the person.
   *
   * @return the repository
   */
  PublicKeyCredentialUserEntityRepository people() {
    return new People();
  }

  /**
   * The passkeys that work on one website.
   *
   * @param site the website's host
   * @return the repository
   */
  UserCredentialRepository credentials(String site) {
    return new Credentials(site);
  }

  /**
   * The user a device's handle names.
   *
   * @param handle the handle
   * @return the user id, or empty for a handle this server never gave out
   */
  static Optional<UUID> userId(Bytes handle) {
    byte[] bytes = handle.getBytes();
    if (bytes.length != Long.BYTES * 2) {
      return Optional.empty();
    }
    ByteBuffer buffer = ByteBuffer.wrap(bytes);
    return Optional.of(new UUID(buffer.getLong(), buffer.getLong()));
  }

  private static Bytes handle(UUID userId) {
    return new Bytes(
        ByteBuffer.allocate(Long.BYTES * 2)
            .putLong(userId.getMostSignificantBits())
            .putLong(userId.getLeastSignificantBits())
            .array());
  }

  private static PublicKeyCredentialUserEntity person(User user) {
    return ImmutablePublicKeyCredentialUserEntity.builder()
        .id(handle(user.getId()))
        .name(user.getEmail())
        .displayName(user.getName())
        .build();
  }

  private static CredentialRecord credential(UserPasskey passkey) {
    UserPasskey.Credential credential = passkey.getCredential();
    UserPasskey.Use use = passkey.getLastUse();
    return ImmutableCredentialRecord.builder()
        .credentialType(PublicKeyCredentialType.PUBLIC_KEY)
        .credentialId(new Bytes(credential.id()))
        .userEntityUserId(handle(passkey.getUserId()))
        .publicKey(new ImmutablePublicKeyCose(credential.publicKey()))
        .signatureCount(use.signatureCount())
        .uvInitialized(use.userVerified())
        .transports(transports(credential.transports()))
        .backupEligible(credential.backupEligible())
        .backupState(use.backedUp())
        .attestationObject(new Bytes(credential.attestationObject()))
        .attestationClientDataJSON(new Bytes(credential.clientDataJson()))
        .label(passkey.getLabel())
        .created(passkey.getCreatedAt())
        .lastUsed(passkey.getLastUsedAt().orElseGet(passkey::getCreatedAt))
        .build();
  }

  private static Set<AuthenticatorTransport> transports(String names) {
    return Arrays.stream(names.split(","))
        .filter(name -> !name.isEmpty())
        .map(AuthenticatorTransport::valueOf)
        .collect(Collectors.toUnmodifiableSet());
  }

  /** People as Spring Security looks them up. An account is never created or removed here. */
  private final class People implements PublicKeyCredentialUserEntityRepository {

    @Override
    public PublicKeyCredentialUserEntity findById(Bytes id) {
      return userId(id)
          .flatMap(userId -> users.findByIdAndStatus(userId, UserStatus.ACTIVE))
          .map(PasskeyStore::person)
          .orElse(null);
    }

    @Override
    public PublicKeyCredentialUserEntity findByUsername(String username) {
      return users.findByEmail(username).map(PasskeyStore::person).orElse(null);
    }

    @Override
    public void save(PublicKeyCredentialUserEntity userEntity) {
      throw new UnsupportedOperationException("Accounts are not created by passkeys");
    }

    @Override
    public void delete(Bytes id) {
      throw new UnsupportedOperationException("Accounts are not deleted by passkeys");
    }
  }

  /** The passkeys of one website as Spring Security reads and saves them. */
  private final class Credentials implements UserCredentialRepository {

    private final String site;

    private Credentials(String site) {
      this.site = site;
    }

    @Override
    public CredentialRecord findByCredentialId(Bytes credentialId) {
      return passkeys
          .findLockedByCredentialId(credentialId.getBytes())
          .map(PasskeyStore::credential)
          .orElse(null);
    }

    @Override
    public List<CredentialRecord> findByUserId(Bytes userId) {
      return userId(userId).map(passkeys::findByUserId).orElseGet(List::of).stream()
          .filter(passkey -> passkey.getSite().equals(site))
          .map(PasskeyStore::credential)
          .toList();
    }

    @Override
    public void save(CredentialRecord record) {
      UserPasskey.Use use =
          new UserPasskey.Use(
              record.getSignatureCount(), record.isUvInitialized(), record.isBackupState());
      Optional<UserPasskey> known =
          passkeys.findLockedByCredentialId(record.getCredentialId().getBytes());
      if (known.isEmpty()) {
        passkeys.saveAndFlush(created(record, use));
      } else if (!known.get().recordUse(use, clock.instant())) {
        // Spring Security compares the counter with the one from registration only
        // (spring-security#19994), so a copied key is caught here.
        throw new DomainException(
            IdentityErrorCode.PASSKEY_REFUSED, "This passkey can no longer be used.");
      }
    }

    @Override
    public void delete(Bytes credentialId) {
      passkeys.findLockedByCredentialId(credentialId.getBytes()).ifPresent(passkeys::delete);
    }

    private UserPasskey created(CredentialRecord record, UserPasskey.Use use) {
      return new UserPasskey(
          userId(record.getUserEntityUserId()).orElseThrow(),
          record.getLabel(),
          site,
          new UserPasskey.Credential(
              record.getCredentialId().getBytes(),
              record.getPublicKey().getBytes(),
              record.getAttestationObject().getBytes(),
              record.getAttestationClientDataJSON().getBytes(),
              record.getTransports().stream()
                  .map(AuthenticatorTransport::getValue)
                  .sorted()
                  .collect(Collectors.joining(",")),
              record.isBackupEligible()),
          use);
    }
  }
}
