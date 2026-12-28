package dev.manish.dishpatch.loyalty.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.loyalty.domain.LedgerEntry;
import dev.manish.dishpatch.loyalty.domain.LedgerLine;
import dev.manish.dishpatch.loyalty.domain.Redemption;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.support.TestData;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class MemberEmailsTest {

  private static final String EMAIL = TestData.email();
  private static final String MASKED =
      "%c***%s".formatted(EMAIL.charAt(0), EMAIL.substring(EMAIL.indexOf('@')));

  @Test
  void mask_hidesTheLocalPart_andHandlesOddAddresses() {
    // A fixed address pins the shape independently of how the mask is built.
    assertThat(MemberEmails.mask("ana.lopez@example.com")).isEqualTo("a***@example.com");
    assertThat(MemberEmails.mask(EMAIL)).isEqualTo(MASKED);
    assertThat(MemberEmails.mask("@example.com")).isEqualTo("***");
    assertThat(MemberEmails.mask("not-an-email")).isEqualTo("***");
  }

  @Test
  void isOwner_onlyForTheOwnerRole() {
    assertThat(MemberEmails.isOwner(caller("ROLE_OWNER"))).isTrue();
    assertThat(MemberEmails.isOwner(caller("ROLE_MANAGER"))).isFalse();
    assertThat(MemberEmails.isOwner(caller("ROLE_STAFF"))).isFalse();
  }

  @Test
  void lists_hideEmailsFromAnOperator_whoCarriesTheOwnersRole() {
    Jwt token =
        Jwt.withTokenValue("token")
            .header("alg", "none")
            .subject(UUID.randomUUID().toString())
            .audience(List.of(TokenAudience.OPERATOR_ACCESS.claimValue()))
            .build();

    assertThat(MemberEmails.showsInLists(caller("ROLE_OWNER"))).isTrue();
    assertThat(MemberEmails.showsInLists(caller("ROLE_MANAGER"))).isFalse();
    assertThat(
            MemberEmails.showsInLists(
                new JwtAuthenticationToken(
                    token, List.of(new SimpleGrantedAuthority("ROLE_OWNER")))))
        .isFalse();
  }

  @Test
  void shown_ledgerRowAndRedemption_maskForNonOwnersOnly() {
    LedgerLine row = row();
    Redemption redemption =
        new Redemption(
            row.id(),
            row.createdAt(),
            row.member(),
            Redemption.Kind.POINTS,
            null,
            null,
            5,
            null,
            null);

    assertThat(MemberEmails.shown(row, true).member().email()).isEqualTo(EMAIL);
    assertThat(MemberEmails.shown(row, false).member().email()).isEqualTo(MASKED);
    assertThat(MemberEmails.shown(row, false).member().name()).isEqualTo("Ana");
    assertThat(MemberEmails.shown(redemption, true).member().email()).isEqualTo(EMAIL);
    assertThat(MemberEmails.shown(redemption, false).member().email()).isEqualTo(MASKED);
  }

  private static UsernamePasswordAuthenticationToken caller(String role) {
    return new UsernamePasswordAuthenticationToken(
        "staff", null, List.of(new SimpleGrantedAuthority(role)));
  }

  private static LedgerLine row() {
    return new LedgerLine(
        UUID.randomUUID(),
        LedgerEntry.Type.EARN,
        10,
        10,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        Instant.parse("2026-12-01T00:00:00Z"),
        new LedgerLine.LedgerMember(UUID.randomUUID(), "Ana", EMAIL));
  }
}
