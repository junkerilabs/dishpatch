package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.CustomerContacts.Contact;
import dev.manish.dishpatch.identity.CustomerContacts.Person;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.support.TestData;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class CustomerContactLookupTest {

  private static final String EMAIL = TestData.email();

  private final UserRepository users = mock(UserRepository.class);
  private final CustomerContactLookup contacts = new CustomerContactLookup(users);

  @Test
  void activeUser_isReachedAtTheirSignInEmail_andOthersNotAtAll() {
    UUID active = UUID.randomUUID();
    UUID disabled = UUID.randomUUID();
    when(users.findByIdAndStatus(active, UserStatus.ACTIVE))
        .thenReturn(Optional.of(new User(EMAIL, "{noop}x", "Bo", Role.CUSTOMER)));
    when(users.findByIdAndStatus(disabled, UserStatus.ACTIVE)).thenReturn(Optional.empty());

    assertThat(contacts.find(active)).contains(new Contact(EMAIL, "Bo"));
    assertThat(contacts.find(disabled)).isEmpty();
  }

  @Test
  void people_areFoundTogether_withTheirPhoneWhenTheyGaveOne() {
    String phone = "+12125550187";
    User ana = saved(new User(EMAIL, "{noop}x", "Ana", Role.CUSTOMER));
    ana.changePhone(phone);
    User bo = saved(new User(TestData.email(), "{noop}x", "Bo", Role.CUSTOMER));
    UUID deleted = UUID.randomUUID();
    Set<UUID> asked = Set.of(ana.getId(), bo.getId(), deleted);
    when(users.findByIdInAndDeletedAtIsNull(asked)).thenReturn(List.of(ana, bo));

    Map<UUID, Person> people = contacts.people(asked);

    assertThat(people)
        .containsOnly(
            entry(ana.getId(), new Person("Ana", EMAIL, Optional.of(phone))),
            entry(bo.getId(), new Person("Bo", bo.getEmail(), Optional.empty())));
    assertThat(people.toString()).doesNotContain("Ana", EMAIL, phone);
  }

  @Test
  void nobodyAskedFor_needsNoQuery() {
    assertThat(contacts.people(Set.of())).isEmpty();
    verifyNoInteractions(users);
  }

  private static User saved(User user) {
    ReflectionTestUtils.setField(user, "id", UUID.randomUUID());
    return user;
  }
}
