package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.error.DomainException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

class StaffMemberTest {

  private static final UUID USER = UUID.randomUUID();
  private static final UUID MAIN_STREET = UUID.randomUUID();
  private static final UUID HARBOR = UUID.randomUUID();
  private static final UUID TILL = UUID.randomUUID();

  @Test
  void owner_worksEverywhere() {
    assertThat(StaffMember.owner(USER).worksAt(HARBOR)).isTrue();
  }

  @Test
  void managerOrStaff_worksOnlyAtTheirLocations() {
    Set<UUID> locations = new HashSet<>(Set.of(MAIN_STREET));
    StaffMember manager = StaffMember.at(USER, locations);
    locations.add(HARBOR);

    assertThat(manager.worksAt(MAIN_STREET)).isTrue();
    assertThat(manager.worksAt(HARBOR)).isFalse();
  }

  @Test
  void signedIn_ownerToken_worksEverywhere_withoutReadingLocations() {
    ManagedLocations none =
        user -> {
          throw new AssertionError("An owner's locations are not read");
        };

    StaffMember owner = StaffMember.signedIn(token(List.of("OWNER")), none);

    assertThat(owner.userId()).isEqualTo(USER);
    assertThat(owner.everyLocation()).isTrue();
  }

  /** A PIN on a till opens the till's location and no other, an owner's too (KAN-363). */
  @Test
  void signedIn_onTill_worksOnlyAtItsLocation() {
    StaffMember owner = StaffMember.signedIn(tokenAt(HARBOR, "OWNER"), user -> Set.of());
    StaffMember manager =
        StaffMember.signedIn(tokenAt(HARBOR, "MANAGER"), user -> Set.of(HARBOR, MAIN_STREET));
    StaffMember movedAway =
        StaffMember.signedIn(tokenAt(HARBOR, "STAFF"), user -> Set.of(MAIN_STREET));

    assertThat(owner.everyLocation()).isFalse();
    assertThat(owner.locationIds()).containsExactly(HARBOR);
    assertThat(owner.owner()).isTrue();
    assertThat(owner.till()).contains(TILL);
    assertThat(manager.locationIds()).containsExactly(HARBOR);
    assertThat(manager.manager()).isTrue();
    assertThat(manager.owner()).isFalse();
    assertThat(movedAway.worksAt(HARBOR)).isFalse();
    assertThat(movedAway.worksAt(MAIN_STREET)).isFalse();
  }

  private static Jwt tokenAt(UUID till, String role) {
    return Jwt.withTokenValue("t")
        .header("alg", "none")
        .subject(USER.toString())
        .audience(List.of(TokenAudience.STAFF.claimValue()))
        .claim(AccessTokenIssuer.ROLES_CLAIM, List.of(role))
        .claim(AccessTokenIssuer.LOCATION_CLAIM, till.toString())
        .claim(AccessTokenIssuer.DEVICE_CLAIM, TILL.toString())
        .build();
  }

  @Test
  void signedIn_operatorInsideTheRestaurant_worksEverywhereAsOperator() {
    Jwt token =
        Jwt.withTokenValue("t")
            .header("alg", "none")
            .subject(USER.toString())
            .audience(List.of(TokenAudience.OPERATOR_ACCESS.claimValue()))
            .claim(AccessTokenIssuer.ROLES_CLAIM, List.of("OPERATOR", "OWNER"))
            .build();

    StaffMember operator = StaffMember.signedIn(token, user -> Set.of());

    assertThat(operator).isEqualTo(StaffMember.operator(USER));
    assertThat(operator.worksAt(HARBOR)).isTrue();
  }

  @Test
  void signedIn_managerToken_worksAtTheAssignedLocations() {
    StaffMember manager =
        StaffMember.signedIn(token(List.of("MANAGER")), user -> Set.of(MAIN_STREET));

    assertThat(manager.everyLocation()).isFalse();
    assertThat(manager.locationIds()).containsExactly(MAIN_STREET);
  }

  @Test
  void signedIn_tokenWithoutRoles_worksOnlyAtAssignedLocations() {
    Jwt token = Jwt.withTokenValue("t").header("alg", "none").subject(USER.toString()).build();

    assertThat(StaffMember.signedIn(token, user -> Set.of()).worksAt(HARBOR)).isFalse();
  }

  private static Jwt token(List<String> roles) {
    return Jwt.withTokenValue("t")
        .header("alg", "none")
        .subject(USER.toString())
        .claim(AccessTokenIssuer.ROLES_CLAIM, roles)
        .build();
  }

  @Test
  void requireChecks_refuseWithTheirOwnCodes() {
    StaffMember manager = StaffMember.at(USER, Set.of(MAIN_STREET));
    manager.requireWorksAt(MAIN_STREET);
    StaffMember.owner(USER).requireEveryLocation();

    assertThatThrownBy(() -> manager.requireWorksAt(HARBOR))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(LocationScopeErrorCode.LOCATION_NOT_ASSIGNED));
    assertThatThrownBy(manager::requireEveryLocation)
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(LocationScopeErrorCode.OWNERS_ONLY));
  }

  @Test
  void missingParts_areRefused() {
    assertThatNullPointerException().isThrownBy(() -> StaffMember.at(null, Set.of()));
    assertThatNullPointerException().isThrownBy(() -> StaffMember.at(USER, null));
  }

  @Test
  void managersAndOwnersAlone_holdManagerRights() {
    ManagedLocations mainStreet = user -> Set.of(MAIN_STREET);

    assertThat(StaffMember.signedIn(token(List.of("OWNER")), mainStreet).manager()).isTrue();
    assertThat(StaffMember.signedIn(token(List.of("MANAGER")), mainStreet).manager()).isTrue();
    assertThat(StaffMember.signedIn(token(List.of("STAFF")), mainStreet).manager()).isFalse();
    assertThat(StaffMember.at(USER, Set.of(MAIN_STREET)).manager()).isFalse();
  }
}
