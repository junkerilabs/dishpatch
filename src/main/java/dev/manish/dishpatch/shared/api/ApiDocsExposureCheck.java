package dev.manish.dishpatch.shared.api;

import java.util.Locale;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Stops the application from starting in production with the OpenAPI document or its browser UI
 * switched on. They belong to local development and staging, where the UI team builds against them;
 * in production they would only map the attack surface for strangers.
 */
@Component
public class ApiDocsExposureCheck implements InitializingBean {

  /** Property naming the deployment environment. */
  static final String ENVIRONMENT_PROPERTY = "dishpatch.environment";

  /** The environment where the documentation must stay off. */
  static final String PRODUCTION = "production";

  private final Environment environment;

  /**
   * Creates the check.
   *
   * @param environment the application's configuration
   */
  public ApiDocsExposureCheck(Environment environment) {
    this.environment = environment;
  }

  /**
   * Fails startup if production would serve the documentation.
   *
   * @throws IllegalStateException if the documentation is on in production
   */
  @Override
  public void afterPropertiesSet() {
    String deployment = environment.getProperty(ENVIRONMENT_PROPERTY, "local");
    if (PRODUCTION.equals(deployment.trim().toLowerCase(Locale.ROOT)) && docsEnabled()) {
      throw new IllegalStateException(
          "The API documentation must stay off in production. Set API_DOCS_ENABLED=false.");
    }
  }

  /**
   * Whether springdoc would serve the document or the browser UI. springdoc serves both unless told
   * otherwise, so a missing setting counts as on.
   *
   * @return true if either is on
   */
  private boolean docsEnabled() {
    return environment.getProperty("springdoc.api-docs.enabled", Boolean.class, true)
        || environment.getProperty("springdoc.swagger-ui.enabled", Boolean.class, true);
  }
}
