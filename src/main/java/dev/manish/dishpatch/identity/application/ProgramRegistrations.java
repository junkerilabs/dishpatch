package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.OutsideProgram;
import dev.manish.dishpatch.identity.domain.ProgramScope;
import dev.manish.dishpatch.identity.infrastructure.OutsideProgramRepository;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import dev.manish.dishpatch.shared.validation.PlainText;
import java.net.URI;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.OAuth2ClientRegistration;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

/**
 * Programs from outside, as Spring Security's authorization server knows them (KAN-372). Any
 * program may register itself and gets the same terms whatever it asks for: no secret, a proof key
 * with every request, a new refresh token at each use, and answers only to its exact addresses.
 */
public class ProgramRegistrations implements RegisteredClientRepository {

  /** One line, and nothing invisible that could change how the website beside it reads. */
  private static final Pattern NAME = Pattern.compile("(?!.*\\p{Cf})" + PlainText.ONE_LINE);

  private static final int MAX_REDIRECT_URI = 500;
  private static final Set<String> THIS_COMPUTER = Set.of("localhost", "127.0.0.1", "[::1]");
  private static final String INVALID_METADATA = "invalid_client_metadata";

  private final OutsideProgramRepository programs;
  private final Clock clock;

  /**
   * Creates the repository.
   *
   * @param programs the table
   * @param clock the time programs register
   */
  public ProgramRegistrations(OutsideProgramRepository programs, Clock clock) {
    this.programs = programs;
    this.clock = clock;
  }

  /**
   * Turns what a program says about itself into its registration.
   *
   * @param request what it says
   * @return the registration, not saved yet
   * @throws OAuth2AuthenticationException when its name or an address can't be accepted
   */
  public RegisteredClient register(OAuth2ClientRegistration request) {
    List<String> redirectUris = request.getRedirectUris();
    if (CollectionUtils.isEmpty(redirectUris)
        || redirectUris.size() > OutsideProgram.MAX_REDIRECT_URIS) {
      throw refused(
          OAuth2ErrorCodes.INVALID_REDIRECT_URI,
          "redirect_uris must hold 1 to %d addresses".formatted(OutsideProgram.MAX_REDIRECT_URIS));
    }
    for (String redirectUri : redirectUris) {
      requireSafe(redirectUri);
    }
    String name =
        StringUtils.hasText(request.getClientName())
            ? request.getClientName().strip()
            : URI.create(redirectUris.getFirst()).getHost();
    if (name.length() > OutsideProgram.MAX_NAME || !NAME.matcher(name).matches()) {
      throw refused(
          INVALID_METADATA,
          "client_name must be one line of at most %d characters"
              .formatted(OutsideProgram.MAX_NAME));
    }
    return registeredClient(
        new OutsideProgram(
            OpaqueTokens.generate(),
            name,
            redirectUris.stream().distinct().toList(),
            clock.instant()),
        UUID.randomUUID());
  }

  /**
   * An answer carries the code, so it may only go to a website over HTTPS or to a program listening
   * on the person's own computer.
   */
  private static void requireSafe(String redirectUri) {
    if (redirectUri.length() <= MAX_REDIRECT_URI && ProgramRequests.isAddress(redirectUri)) {
      URI uri = URI.create(redirectUri);
      boolean secure =
          "https".equalsIgnoreCase(uri.getScheme())
              || ("http".equalsIgnoreCase(uri.getScheme())
                  && THIS_COMPUTER.contains(uri.getHost().toLowerCase(Locale.ROOT)));
      if (secure && uri.getRawUserInfo() == null && uri.getRawFragment() == null) {
        return;
      }
    }
    throw refused(
        OAuth2ErrorCodes.INVALID_REDIRECT_URI,
        "Redirect addresses must use https, or http on localhost, with no fragment or user name");
  }

  @Override
  public void save(RegisteredClient client) {
    programs.saveAndFlush(
        new OutsideProgram(
            client.getClientId(),
            client.getClientName(),
            List.copyOf(client.getRedirectUris()),
            clock.instant()));
  }

  @Override
  public RegisteredClient findById(String id) {
    return programs.findById(UUID.fromString(id)).map(ProgramRegistrations::from).orElse(null);
  }

  @Override
  public RegisteredClient findByClientId(String clientId) {
    return find(clientId).map(ProgramRegistrations::from).orElse(null);
  }

  /**
   * The program with a client id.
   *
   * @param clientId the id
   * @return the program, or empty when it isn't registered
   */
  Optional<OutsideProgram> find(String clientId) {
    // PostgreSQL text holds no zero character, so one in a request can't name a program.
    return clientId.indexOf('\0') >= 0 ? Optional.empty() : programs.findByClientId(clientId);
  }

  /**
   * A program with the terms every program gets.
   *
   * @param program a saved program
   * @return how the authorization server treats it
   */
  static RegisteredClient from(OutsideProgram program) {
    return registeredClient(program, program.getId());
  }

  private static RegisteredClient registeredClient(OutsideProgram program, UUID id) {
    return RegisteredClient.withId(id.toString())
        .clientId(program.getClientId())
        .clientName(program.getName())
        .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
        .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
        .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
        .redirectUris(addresses -> addresses.addAll(program.getRedirectUris()))
        .scopes(scopes -> scopes.addAll(ProgramScope.allValues()))
        .clientSettings(ClientSettings.builder().requireProofKey(true).build())
        .tokenSettings(TokenSettings.builder().reuseRefreshTokens(false).build())
        .build();
  }

  private static OAuth2AuthenticationException refused(String code, String why) {
    return new OAuth2AuthenticationException(new OAuth2Error(code, why, null));
  }
}
