package dev.manish.architecturefixtures.versionlesstoken.identity.application;

import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.IssuedAccessToken;
import java.util.List;
import java.util.UUID;

public class VersionlessToken {
  private final AccessTokenIssuer tokens;

  public VersionlessToken(AccessTokenIssuer tokens) {
    this.tokens = tokens;
  }

  public IssuedAccessToken issue(UUID operatorId) {
    return tokens.issueForOperator(operatorId, List.of("OPERATOR"));
  }
}
