package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import dev.manish.dishpatch.shared.security.AccessTokenProperties.PrivateKeys;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestKeys;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;

/** Issues tokens and checks them with the same verifiers the filter chain uses. */
class AccessTokenTest {

  private static final String ISSUER = "https://api.test.invalid";
  private static final String CUSTOMER_KEY = TestData.secret("", 64);
  private static final String STAFF_KEY = TestData.secret("", 64);
  private static final String OPERATOR_KEY = TestData.secret("", 64);
  private static final Instant NOW = Instant.parse("2026-12-18T12:00:00Z");
  private static final UUID USER = UUID.fromString("0b1f4c7e-3c2a-4f1e-9d7a-5a8e2c6b1d40");
  private static final UUID TENANT = UUID.fromString("7d2e9a10-6b4c-4c3f-8e21-9f0a1b2c3d4e");

  private final AccessTokenProperties properties = properties(List.of(CUSTOMER_KEY));
  private final AccessTokenIssuer issuer = new AccessTokenIssuer(properties, at(NOW));

  @Test
  void issueForTenant_customer_verifiesWithItsClaims() {
    IssuedAccessToken token =
        issuer.issueForTenant(TokenAudience.CUSTOMER, USER, TENANT, List.of("customer"), true);

    Jwt jwt = decode(TokenAudience.CUSTOMER, token.value(), NOW);

    assertThat(jwt.getSubject()).isEqualTo(USER.toString());
    assertThat(jwt.getIssuer()).hasToString(ISSUER + "/customer");
    assertThat(jwt.getAudience()).containsExactly("customer");
    assertThat(jwt.getClaimAsString(AccessTokenIssuer.TENANT_CLAIM)).isEqualTo(TENANT.toString());
    assertThat(jwt.getClaimAsStringList(AccessTokenIssuer.ROLES_CLAIM)).containsExactly("customer");
    assertThat(jwt.getIssuedAt()).isEqualTo(NOW);
    assertThat(jwt.getExpiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(15)));
    assertThat(token.expiresAt()).isEqualTo(jwt.getExpiresAt());
    assertThat(jwt.getHeaders())
        .containsEntry("alg", "HS256")
        .containsEntry("typ", AccessTokenIssuer.JWT_TYPE)
        .containsKey("kid");
  }

  @Test
  void issueForTenant_emailVerified_becomesTheClaimAndTheAuthority() {
    Jwt verified =
        decode(
            TokenAudience.CUSTOMER,
            issuer
                .issueForTenant(TokenAudience.CUSTOMER, USER, TENANT, List.of("CUSTOMER"), true)
                .value(),
            NOW);
    Jwt unverified =
        decode(
            TokenAudience.CUSTOMER,
            issuer
                .issueForTenant(TokenAudience.CUSTOMER, USER, TENANT, List.of("CUSTOMER"), false)
                .value(),
            NOW);

    assertThat(verified.getClaimAsBoolean(AccessTokenIssuer.EMAIL_VERIFIED_CLAIM)).isTrue();
    assertThat(unverified.getClaimAsBoolean(AccessTokenIssuer.EMAIL_VERIFIED_CLAIM)).isFalse();
    assertThat(authorities(verified))
        .contains("ROLE_CUSTOMER", AccessTokenConfiguration.EMAIL_VERIFIED_AUTHORITY);
    assertThat(authorities(unverified))
        .contains("ROLE_CUSTOMER")
        .doesNotContain(AccessTokenConfiguration.EMAIL_VERIFIED_AUTHORITY);
  }

  @Test
  void issueForOperator_anyOperator_hasNoEmailVerifiedClaim() {
    Jwt jwt =
        decode(
            TokenAudience.OPERATOR,
            issuer.issueForOperator(USER, List.of("OPERATOR")).value(),
            NOW);

    assertThat(jwt.hasClaim(AccessTokenIssuer.EMAIL_VERIFIED_CLAIM)).isFalse();
    assertThat(authorities(jwt)).doesNotContain(AccessTokenConfiguration.EMAIL_VERIFIED_AUTHORITY);
  }

  @Test
  void issueForOperator_anyOperator_hasNoTenant() {
    IssuedAccessToken token = issuer.issueForOperator(USER, List.of("platform_operator"));

    Jwt jwt = decode(TokenAudience.OPERATOR, token.value(), NOW);

    assertThat(jwt.hasClaim(AccessTokenIssuer.TENANT_CLAIM)).isFalse();
    assertThat(jwt.getAudience()).containsExactly("operator");
    assertThat(token.expiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(5)));
  }

  @Test
  void issueForTenant_operatorAudience_isRefused() {
    assertThatThrownBy(
            () -> issuer.issueForTenant(TokenAudience.OPERATOR, USER, TENANT, List.of(), true))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void issueForTenant_operatorAccessAudience_isRefused() {
    assertThatThrownBy(() ->
            issuer.issueForTenant(TokenAudience.OPERATOR_ACCESS, USER, TENANT, List.of(), true))
        .isInstanceOf(IllegalArgumentException.class);
  }

  /** An operator inside a restaurant: their token ends with the session it names (KAN-349). */
  @Test
  void issueForOperatorAccess_anyOperator_endsWithTheSession() {
    UUID session = UUID.randomUUID();
    Instant codeEnteredAt = NOW.minus(Duration.ofMinutes(3));
    Instant ends = NOW.plus(Duration.ofMinutes(42));

    IssuedAccessToken token =
        issuer.issueForOperatorAccess(
            USER,
            TENANT,
            List.of("OPERATOR", "OPERATOR_SUPPORT", "OWNER"),
            new OperatorAccessGrant(session, codeEnteredAt, ends, 7));

    Jwt jwt = decode(TokenAudience.OPERATOR_ACCESS, token.value(), NOW);
    assertThat(jwt.getSubject()).isEqualTo(USER.toString());
    assertThat(jwt.getAudience()).containsExactly("operator-access");
    assertThat(jwt.getClaimAsString(AccessTokenIssuer.TENANT_CLAIM)).isEqualTo(TENANT.toString());
    assertThat(jwt.getClaimAsString(AccessTokenIssuer.ACCESS_SESSION_CLAIM))
        .isEqualTo(session.toString());
    assertThat(jwt.getClaimAsInstant(AccessTokenIssuer.AUTH_TIME_CLAIM)).isEqualTo(codeEnteredAt);
    assertThat(((Number) jwt.getClaim(AccessTokenIssuer.TOKEN_VERSION_CLAIM)).longValue())
        .isEqualTo(7);
    assertThat(token.expiresAt()).isEqualTo(ends);
    assertThat(jwt.getExpiresAt()).isEqualTo(ends);
  }

  /** Both are signed with the operators' keys, so only the issuer and audience tell them apart. */
  @Test
  void decode_operatorTokens_areNotInterchangeable() {
    String inside =
        issuer
            .issueForOperatorAccess(
                USER,
                TENANT,
                List.of("OPERATOR"),
                new OperatorAccessGrant(UUID.randomUUID(), NOW, NOW.plus(Duration.ofHours(1)), 0))
            .value();
    String console = issuer.issueForOperator(USER, List.of("OPERATOR")).value();

    assertRejected(TokenAudience.OPERATOR, inside, NOW);
    assertRejected(TokenAudience.STAFF, inside, NOW);
    assertRejected(TokenAudience.OPERATOR_ACCESS, console, NOW);
  }

  @Test
  void issueForDevice_namesTheDeviceItsKindAndItsLocation() {
    UUID location = UUID.randomUUID();

    IssuedAccessToken token = issuer.issueForDevice(USER, TENANT, location, DeviceKind.KITCHEN);

    Jwt jwt = decode(TokenAudience.DEVICE, token.value(), NOW);
    assertThat(jwt.getSubject()).isEqualTo(USER.toString());
    assertThat(jwt.getAudience()).containsExactly("device");
    assertThat(jwt.getClaimAsString(AccessTokenIssuer.TENANT_CLAIM)).isEqualTo(TENANT.toString());
    assertThat(jwt.getClaimAsString(AccessTokenIssuer.LOCATION_CLAIM))
        .isEqualTo(location.toString());
    assertThat(authorities(jwt)).contains("ROLE_DEVICE_KITCHEN");
    assertThat(token.expiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(15)));
  }

  /** Both are signed with the staff's keys, so only the issuer and audience tell them apart. */
  @Test
  void decode_deviceAndStaffTokens_areNotInterchangeable() {
    String device = issuer.issueForDevice(USER, TENANT, UUID.randomUUID(), DeviceKind.TILL).value();
    String staff =
        issuer.issueForTenant(TokenAudience.STAFF, USER, TENANT, List.of("STAFF"), true).value();

    assertRejected(TokenAudience.STAFF, device, NOW);
    assertRejected(TokenAudience.CUSTOMER, device, NOW);
    assertRejected(TokenAudience.DEVICE, staff, NOW);
  }

  @Test
  void decode_tokenForAnotherAudience_isRejected() {
    String customer =
        issuer.issueForTenant(TokenAudience.CUSTOMER, USER, TENANT, List.of(), true).value();

    assertRejected(TokenAudience.STAFF, customer, NOW);
    assertRejected(TokenAudience.OPERATOR, customer, NOW);
  }

  @Test
  void decode_expiredToken_isRejected() {
    String token =
        issuer.issueForTenant(TokenAudience.STAFF, USER, TENANT, List.of(), true).value();

    assertThatCode(() -> decode(TokenAudience.STAFF, token, NOW.plus(Duration.ofMinutes(15))))
        .doesNotThrowAnyException();
    assertRejected(TokenAudience.STAFF, token, NOW.plus(Duration.ofMinutes(17)));
  }

  @Test
  void decode_tamperedPayload_isRejected() {
    String token =
        issuer
            .issueForTenant(TokenAudience.CUSTOMER, USER, TENANT, List.of("customer"), true)
            .value();
    String[] parts = token.split("\\.");
    String payload =
        new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)
            .replace("\"customer\"]", "\"owner\"]");
    String tampered =
        parts[0]
            + "."
            + Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(payload.getBytes(StandardCharsets.UTF_8))
            + "."
            + parts[2];

    assertRejected(TokenAudience.CUSTOMER, tampered, NOW);
  }

  @Test
  void decode_unsignedToken_isRejected() {
    String header = base64Url("{\"alg\":\"none\",\"typ\":\"at+jwt\"}");
    String claims = base64Url(validClaims(TokenAudience.CUSTOMER).build().toString());

    assertRejected(TokenAudience.CUSTOMER, header + "." + claims + ".", NOW);
  }

  @Test
  void decode_otherHmacAlgorithmWithTheRightKey_isRejected() throws Exception {
    String token =
        sign(
            JWSAlgorithm.HS512, CUSTOMER_KEY, AccessTokenIssuer.JWT_TYPE, UnaryOperator.identity());

    assertRejected(TokenAudience.CUSTOMER, token, NOW);
  }

  @Test
  void decode_rsaSignedToken_isRejected() throws Exception {
    RSAKey rsa = new RSAKeyGenerator(2048).generate();
    SignedJWT jwt =
        new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.RS256)
                .type(new JOSEObjectType(AccessTokenIssuer.JWT_TYPE))
                .build(),
            validClaims(TokenAudience.CUSTOMER).build());
    jwt.sign(new RSASSASigner(rsa));

    assertRejected(TokenAudience.CUSTOMER, jwt.serialize(), NOW);
  }

  @Test
  void decode_hmacTokenWithRightKey_isAccepted() throws Exception {
    // Proves the helper builds tokens the verifier accepts, so the rejections below are real.
    String token =
        sign(
            JWSAlgorithm.HS256, CUSTOMER_KEY, AccessTokenIssuer.JWT_TYPE, UnaryOperator.identity());

    assertThatCode(() -> decode(TokenAudience.CUSTOMER, token, NOW)).doesNotThrowAnyException();
  }

  @Test
  void decode_plainJwtType_isRejected() throws Exception {
    String token = sign(JWSAlgorithm.HS256, CUSTOMER_KEY, "JWT", UnaryOperator.identity());

    assertRejected(TokenAudience.CUSTOMER, token, NOW);
  }

  @Test
  void decode_tenantTokenWithoutTenant_isRejected() throws Exception {
    String token =
        sign(
            JWSAlgorithm.HS256,
            CUSTOMER_KEY,
            AccessTokenIssuer.JWT_TYPE,
            claims -> claims.claim(AccessTokenIssuer.TENANT_CLAIM, null));

    assertRejected(TokenAudience.CUSTOMER, token, NOW);
  }

  @Test
  void decode_tenantThatIsNotAnId_isRejected() throws Exception {
    String token =
        sign(
            JWSAlgorithm.HS256,
            CUSTOMER_KEY,
            AccessTokenIssuer.JWT_TYPE,
            claims -> claims.claim(AccessTokenIssuer.TENANT_CLAIM, "acme"));

    assertRejected(TokenAudience.CUSTOMER, token, NOW);
  }

  @Test
  void decode_subjectThatIsNotAnId_isRejected() throws Exception {
    String token =
        sign(
            JWSAlgorithm.HS256,
            CUSTOMER_KEY,
            AccessTokenIssuer.JWT_TYPE,
            claims -> claims.subject("admin"));

    assertRejected(TokenAudience.CUSTOMER, token, NOW);
  }

  @Test
  void decode_withoutExpiry_isRejected() throws Exception {
    String token =
        sign(
            JWSAlgorithm.HS256,
            CUSTOMER_KEY,
            AccessTokenIssuer.JWT_TYPE,
            claims -> claims.expirationTime(null));

    assertRejected(TokenAudience.CUSTOMER, token, NOW);
  }

  @Test
  void decode_afterRotation_acceptsOldTokensUntilTheOldKeyIsRemoved() {
    String newKey = TestData.secret("", 64);
    String oldToken =
        issuer.issueForTenant(TokenAudience.CUSTOMER, USER, TENANT, List.of(), true).value();
    AccessTokenProperties rotated = properties(List.of(newKey, CUSTOMER_KEY));
    AccessTokenProperties oldRemoved = properties(List.of(newKey));
    String newToken =
        new AccessTokenIssuer(rotated, at(NOW))
            .issueForTenant(TokenAudience.CUSTOMER, USER, TENANT, List.of(), true)
            .value();

    assertThatCode(() -> decode(rotated, TokenAudience.CUSTOMER, oldToken, NOW))
        .doesNotThrowAnyException();
    assertThatCode(() -> decode(oldRemoved, TokenAudience.CUSTOMER, newToken, NOW))
        .doesNotThrowAnyException();
    assertThatThrownBy(() -> decode(oldRemoved, TokenAudience.CUSTOMER, oldToken, NOW))
        .isInstanceOf(JwtException.class);
  }

  @Test
  void issueForTenant_withPrivateKey_signsWithItAndNamesItsPublishedKey() throws Exception {
    AccessTokenProperties settings = properties(List.of(CUSTOMER_KEY), List.of(TestKeys.rsa(2048)));

    SignedJWT token = SignedJWT.parse(customerToken(settings));

    List<RSAKey> published =
        new AccessTokenIssuer(settings, at(NOW)).publicKeys(TokenAudience.CUSTOMER);
    assertThat(published)
        .singleElement()
        .satisfies(key -> {
          assertThat(key.isPrivate()).isFalse();
          assertThat(key.getKeyID()).isEqualTo(token.getHeader().getKeyID());
          assertThat(token.verify(new RSASSAVerifier(key))).isTrue();
        });
    assertThat(token.getHeader().getAlgorithm()).isEqualTo(JWSAlgorithm.RS256);
    assertAccepted(settings, token.serialize());
  }

  @Test
  void publicKeys_audienceThatSignsWithSecret_isEmpty() {
    assertThat(issuer.publicKeys(TokenAudience.CUSTOMER)).isEmpty();
  }

  @Test
  void decode_switchToPrivateKey_acceptsOldTokensUntilTheSecretIsRemoved() {
    String privateKey = TestKeys.rsa(2048);
    AccessTokenProperties switched = properties(List.of(CUSTOMER_KEY), List.of(privateKey));
    AccessTokenProperties secretRemoved = properties(List.of(), List.of(privateKey));
    String oldToken = customerToken(properties);

    assertAccepted(switched, oldToken);
    assertAccepted(switched, customerToken(switched));
    assertAccepted(secretRemoved, customerToken(switched));
    assertRejected(secretRemoved, oldToken);
  }

  @Test
  void decode_privateKeyRotation_acceptsOldTokensUntilTheOldKeyIsRemoved() {
    String oldKey = TestKeys.rsa(2048);
    String newKey = TestKeys.rsa(2048);
    AccessTokenProperties before = properties(List.of(), List.of(oldKey));
    AccessTokenProperties rotated = properties(List.of(), List.of(newKey, oldKey));
    AccessTokenProperties oldRemoved = properties(List.of(), List.of(newKey));

    assertAccepted(rotated, customerToken(before));
    assertAccepted(oldRemoved, customerToken(rotated));
    assertRejected(oldRemoved, customerToken(before));
  }

  @Test
  void decode_tokenSignedByAnotherPrivateKey_isRejected() {
    AccessTokenProperties settings = properties(List.of(CUSTOMER_KEY), List.of(TestKeys.rsa(2048)));

    assertRejected(settings, customerToken(properties(List.of(), List.of(TestKeys.rsa(2048)))));
  }

  @Test
  void decode_hmacMadeWithThePublicKey_isRejected() throws Exception {
    // The classic algorithm swap: the public key is public, so it must never work as a secret.
    AccessTokenProperties settings = properties(List.of(CUSTOMER_KEY), List.of(TestKeys.rsa(2048)));
    RSAKey published =
        new AccessTokenIssuer(settings, at(NOW)).publicKeys(TokenAudience.CUSTOMER).getFirst();
    SignedJWT forged =
        new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.HS256)
                .type(new JOSEObjectType(AccessTokenIssuer.JWT_TYPE))
                .keyID(published.getKeyID())
                .build(),
            validClaims(TokenAudience.CUSTOMER).build());
    forged.sign(new MACSigner(published.toRSAPublicKey().getEncoded()));

    assertRejected(settings, forged.serialize());
  }

  @Test
  void issuedAccessToken_toString_hidesTheToken() {
    IssuedAccessToken token =
        issuer.issueForTenant(TokenAudience.CUSTOMER, USER, TENANT, List.of(), true);

    assertThat(token.toString()).doesNotContain(token.value());
  }

  private static List<String> authorities(Jwt jwt) {
    return AccessTokenConfiguration.rolesAsAuthorities().convert(jwt).getAuthorities().stream()
        .map(GrantedAuthority::getAuthority)
        .toList();
  }

  private Jwt decode(TokenAudience audience, String token, Instant at) {
    return decode(properties, audience, token, at);
  }

  private static Jwt decode(
      AccessTokenProperties settings, TokenAudience audience, String token, Instant at) {
    return AccessTokenConfiguration.decoder(settings, audience, at(at)).decode(token);
  }

  private void assertRejected(TokenAudience audience, String token, Instant at) {
    assertThatThrownBy(() -> decode(audience, token, at)).isInstanceOf(JwtException.class);
  }

  private static void assertRejected(AccessTokenProperties settings, String token) {
    assertThatThrownBy(() -> decode(settings, TokenAudience.CUSTOMER, token, NOW))
        .isInstanceOf(JwtException.class);
  }

  private static String sign(
      JWSAlgorithm algorithm,
      String secret,
      String type,
      UnaryOperator<JWTClaimsSet.Builder> change)
      throws Exception {
    SignedJWT jwt =
        new SignedJWT(
            new JWSHeader.Builder(algorithm).type(new JOSEObjectType(type)).build(),
            change.apply(validClaims(TokenAudience.CUSTOMER)).build());
    jwt.sign(new MACSigner(secret.getBytes(StandardCharsets.UTF_8)));
    return jwt.serialize();
  }

  private static JWTClaimsSet.Builder validClaims(TokenAudience audience) {
    return new JWTClaimsSet.Builder()
        .issuer(audience.issuer(ISSUER))
        .audience(audience.claimValue())
        .subject(USER.toString())
        .issueTime(Date.from(NOW))
        .expirationTime(Date.from(NOW.plus(Duration.ofMinutes(5))))
        .claim(AccessTokenIssuer.ROLES_CLAIM, List.of("customer"))
        .claim(AccessTokenIssuer.TENANT_CLAIM, TENANT.toString());
  }

  private static String base64Url(String json) {
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(json.getBytes(StandardCharsets.UTF_8));
  }

  private static AccessTokenProperties properties(List<String> customerKeys) {
    return properties(customerKeys, List.of());
  }

  private static AccessTokenProperties properties(
      List<String> customerKeys, List<String> customerPrivateKeys) {
    return new AccessTokenProperties(
        ISSUER,
        Duration.ofMinutes(15),
        customerKeys,
        List.of(STAFF_KEY),
        List.of(OPERATOR_KEY),
        Duration.ofMinutes(5),
        Duration.ofMinutes(2),
        new PrivateKeys(customerPrivateKeys, null, null));
  }

  private static String customerToken(AccessTokenProperties settings) {
    return new AccessTokenIssuer(settings, at(NOW))
        .issueForTenant(TokenAudience.CUSTOMER, USER, TENANT, List.of(), true)
        .value();
  }

  private static void assertAccepted(AccessTokenProperties settings, String token) {
    assertThatCode(() -> decode(settings, TokenAudience.CUSTOMER, token, NOW))
        .doesNotThrowAnyException();
  }

  private static Clock at(Instant instant) {
    return Clock.fixed(instant, ZoneOffset.UTC);
  }
}
