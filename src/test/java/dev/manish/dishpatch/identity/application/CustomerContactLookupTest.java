package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.CustomerContacts.Contact;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CustomerContactLookupTest {

  private final UserRepository users = mock(UserRepository.class);
  private final CustomerContactLookup contacts = new CustomerContactLookup(users);

  @Test
  void activeUser_isReachedAtTheirSignInEmail_andOthersNotAtAll() {
    UUID active = UUID.randomUUID();
    UUID disabled = UUID.randomUUID();
    when(users.findByIdAndStatus(active, UserStatus.ACTIVE))
        .thenReturn(Optional.of(new User("bo@example.com", "{noop}x", "Bo", Role.CUSTOMER)));
    when(users.findByIdAndStatus(disabled, UserStatus.ACTIVE)).thenReturn(Optional.empty());

    assertThat(contacts.find(active)).contains(new Contact("bo@example.com", "Bo"));
    assertThat(contacts.find(disabled)).isEmpty();
  }
}
