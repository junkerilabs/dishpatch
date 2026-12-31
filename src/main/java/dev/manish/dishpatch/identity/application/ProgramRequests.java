package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.OutsideProgram;
import dev.manish.dishpatch.identity.domain.ProgramScope;
import dev.manish.dishpatch.identity.infrastructure.ProgramSessionRows.CodeRequest;
import dev.manish.dishpatch.shared.error.DomainException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationResponseType;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.core.endpoint.PkceParameterNames;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationContext;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationException;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationValidator;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;

/**
 * Checks what an outside program asks a person to approve (KAN-372). The same checks run twice:
 * where the program sends the person first, and again at the approval, since the request passes
 * through the person's browser in between and nothing about it is stored.
 */
public class ProgramRequests {

  /** The one address programs get tokens for (KAN-396), below this API's public address. */
  public static final String RESOURCE_PATH = "/mcp";

  /** The error for a token asked for another address than this API's (RFC 8707). */
  static final String INVALID_TARGET = "invalid_target";

  /** The only way a program may prove that a code is its own. */
  static final String PROOF_METHOD = "S256";

  /** A SHA-256 in URL-safe Base64, which is what S256 makes. */
  private static final Pattern PROOF = Pattern.compile("[A-Za-z0-9_-]{43}");

  private static final Authentication NOBODY =
      new AnonymousAuthenticationToken(
          "program-request", "anonymous", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS"));

  private final ProgramRegistrations registrations;
  private final String issuer;
  private final String resource;

  /**
   * Creates the checks.
   *
   * @param registrations the programs
   * @param issuer this API's public address, which also names it in answers
   */
  public ProgramRequests(ProgramRegistrations registrations, String issuer) {
    this.registrations = registrations;
    this.issuer = issuer;
    this.resource = issuer + RESOURCE_PATH;
  }

  /**
   * The checks Spring Security makes on every request, and that it asks only for this API. Hand it
   * to the authorization server.
   *
   * @return the validator
   */
  public Consumer<OAuth2AuthorizationCodeRequestAuthenticationContext> validator() {
    Consumer<OAuth2AuthorizationCodeRequestAuthenticationContext> readable =
        ProgramRequests::requireReadable;
    return readable
        .andThen(
            OAuth2AuthorizationCodeRequestAuthenticationValidator.DEFAULT_REDIRECT_URI_VALIDATOR)
        .andThen(OAuth2AuthorizationCodeRequestAuthenticationValidator.DEFAULT_SCOPE_VALIDATOR)
        .andThen(this::requireTarget);
  }

  /** Before the redirect address is compared, which needs one that can be taken apart. */
  private static void requireReadable(OAuth2AuthorizationCodeRequestAuthenticationContext context) {
    OAuth2AuthorizationCodeRequestAuthenticationToken request = context.getAuthentication();
    if (request.getAdditionalParameters().containsKey(OAuth2ParameterNames.REQUEST_URI)) {
      throw answeredHere("request_uri is not supported");
    }
    if (!StringUtils.hasText(request.getRedirectUri())) {
      throw answeredHere("redirect_uri is required");
    }
    if (!isAddress(request.getRedirectUri())) {
      throw answeredHere("redirect_uri isn't an address");
    }
  }

  private static OAuth2AuthorizationCodeRequestAuthenticationException answeredHere(String why) {
    return new OAuth2AuthorizationCodeRequestAuthenticationException(
        new OAuth2Error(OAuth2ErrorCodes.INVALID_REQUEST, why, null), null);
  }

  /**
   * Whether an answer can be sent to an address.
   *
   * @param text what a program calls an address
   * @return true for a complete address with nothing in it that has to be encoded first
   */
  static boolean isAddress(String text) {
    try {
      return new URI(text).getHost() != null
          && UriComponentsBuilder.fromUriString(text).build(true).getPort() >= -1;
    } catch (URISyntaxException | IllegalArgumentException | IllegalStateException e) {
      return false;
    }
  }

  /** Only after the redirect address was checked, since these refusals are sent there. */
  private void requireTarget(OAuth2AuthorizationCodeRequestAuthenticationContext context) {
    OAuth2AuthorizationCodeRequestAuthenticationToken request = context.getAuthentication();
    Object asked = request.getAdditionalParameters().get(ProgramAuthorizations.RESOURCE);
    if (asked != null && !resource.equals(asked)) {
      throw new OAuth2AuthorizationCodeRequestAuthenticationException(
          new OAuth2Error(INVALID_TARGET, "The only resource here is " + resource, null), request);
    }
    if (request.getAdditionalParameters().get(PkceParameterNames.CODE_CHALLENGE)
            instanceof String challenge
        && !challenge.isEmpty()
        && !PROOF.matcher(challenge).matches()) {
      throw new OAuth2AuthorizationCodeRequestAuthenticationException(
          new OAuth2Error(OAuth2ErrorCodes.INVALID_REQUEST, "code_challenge isn't one", null),
          request);
    }
  }

  /**
   * Reads and checks a request as it reached the approval page.
   *
   * @param query the page's own query, as the authorization endpoint passed it on
   * @return what the program asks for
   * @throws DomainException with {@link IdentityErrorCode#INVALID_PROGRAM_REQUEST} when it can't be
   *     approved, such as an address that isn't the program's
   */
  Request read(String query) {
    Map<String, String> parameters = parameters(query);
    if (!OAuth2AuthorizationResponseType.CODE
        .getValue()
        .equals(parameters.get(OAuth2ParameterNames.RESPONSE_TYPE))) {
      throw refused("The request isn't one for a code");
    }
    String clientId = parameters.get(OAuth2ParameterNames.CLIENT_ID);
    OutsideProgram program =
        StringUtils.hasText(clientId)
            ? registrations.find(clientId).orElseThrow(() -> refused("The program is not known"))
            : null;
    if (program == null) {
      throw refused("The request names no program");
    }
    String scope = parameters.get(OAuth2ParameterNames.SCOPE);
    Set<String> scopes =
        StringUtils.hasText(scope) ? Set.of(distinctWords(scope)) : Set.copyOf(everyScope());
    OAuth2AuthorizationCodeRequestAuthenticationToken request =
        new OAuth2AuthorizationCodeRequestAuthenticationToken(
            issuer,
            clientId,
            NOBODY,
            parameters.get(OAuth2ParameterNames.REDIRECT_URI),
            parameters.get(OAuth2ParameterNames.STATE),
            scopes,
            Map.copyOf(parameters));
    try {
      validator()
          .andThen(
              OAuth2AuthorizationCodeRequestAuthenticationValidator
                  .DEFAULT_CODE_CHALLENGE_VALIDATOR)
          .accept(
              OAuth2AuthorizationCodeRequestAuthenticationContext.with(request)
                  .registeredClient(ProgramRegistrations.from(program))
                  .build());
    } catch (OAuth2AuthorizationCodeRequestAuthenticationException e) {
      throw new DomainException(
          IdentityErrorCode.INVALID_PROGRAM_REQUEST,
          "The program's request can't be approved: " + e.getError().getErrorCode());
    }
    return new Request(
        program,
        ProgramScope.among(scopes),
        new CodeRequest(
            resource, request.getRedirectUri(), parameters.get(PkceParameterNames.CODE_CHALLENGE)),
        request.getState());
  }

  private static List<String> everyScope() {
    return ProgramScope.allValues();
  }

  private static String[] distinctWords(String scope) {
    return StringUtils.removeDuplicateStrings(StringUtils.tokenizeToStringArray(scope, " "));
  }

  private static Map<String, String> parameters(String query) {
    MultiValueMap<String, String> encoded =
        UriComponentsBuilder.newInstance()
            .query(query.startsWith("?") ? query.substring(1) : query)
            .build()
            .getQueryParams();
    Map<String, String> parameters = new HashMap<>();
    encoded.forEach((name, values) -> {
      if (values.size() != 1) {
        throw refused("The request says something twice");
      }
      String value = values.getFirst();
      if (value != null && parameters.put(decoded(name), decoded(value)) != null) {
        throw refused("The request says something twice");
      }
    });
    return parameters;
  }

  private static String decoded(String text) {
    try {
      return UriUtils.decode(text.replace('+', ' '), StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      throw refused("The request isn't written right");
    }
  }

  /**
   * Where to send the person with an answer.
   *
   * @param request the request it answers
   * @param name the answer's name, {@code code} or {@code error}
   * @param value the answer
   * @return the program's address with the answer
   */
  String answer(Request request, String name, String value) {
    return answer(request.code().redirectUri(), request.state(), name, value);
  }

  /**
   * An answer to a program. It names this API, so a program that talks to several servers knows
   * whose answer it is (RFC 9207).
   *
   * @param redirectUri an address the program registered
   * @param state what it wants back, or null
   * @param name the answer's name, {@code code} or {@code error}
   * @param value the answer
   * @return the address with the answer
   */
  public String answer(String redirectUri, @Nullable String state, String name, String value) {
    UriComponentsBuilder address =
        UriComponentsBuilder.fromUriString(redirectUri).queryParam(name, encoded(value));
    if (StringUtils.hasText(state)) {
      address.queryParam(OAuth2ParameterNames.STATE, encoded(state));
    }
    return address.queryParam("iss", encoded(issuer)).build(true).toUriString();
  }

  private static String encoded(String value) {
    return UriUtils.encode(value, StandardCharsets.UTF_8);
  }

  private static DomainException refused(String why) {
    return new DomainException(IdentityErrorCode.INVALID_PROGRAM_REQUEST, why);
  }

  /**
   * A request that may be approved.
   *
   * @param program who asks
   * @param scopes what it asks to do
   * @param code what its token request has to match
   * @param state what it wants back with the answer, or null
   */
  record Request(
      OutsideProgram program,
      List<ProgramScope> scopes,
      CodeRequest code,
      @Nullable String state) {}
}
