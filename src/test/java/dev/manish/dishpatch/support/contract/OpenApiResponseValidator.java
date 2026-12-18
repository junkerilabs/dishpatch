package dev.manish.dishpatch.support.contract;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.dialect.Dialects;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * Checks HTTP responses against an OpenAPI 3.1 document: the status is documented for the
 * operation, every required header is present and matches its schema, the content type is one the
 * operation declares, and a JSON body matches its JSON Schema (draft 2020-12, with formats
 * asserted).
 *
 * <p>An instance is immutable and safe to share between tests.
 */
public final class OpenApiResponseValidator {

  /** The committed contract, relative to the project directory. */
  public static final Path COMMITTED_CONTRACT = Path.of("docs", "api", "openapi.json");

  /** Base IRI the document is registered under, so schema pointers resolve inside it. */
  private static final String BASE = "https://contract.invalid/openapi.json";

  /** Characters a URI fragment may hold unescaped (RFC 3986, section 3.5). */
  private static final String FRAGMENT_SAFE =
      "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-._~!$&'()*+,;=:@/?";

  /** Upper bound on chained {@code $ref}s, so a reference cycle fails instead of looping. */
  private static final int MAX_REF_DEPTH = 10;

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The committed contract, read once. */
  private static volatile OpenApiResponseValidator committed;

  private final JsonNode document;
  private final SchemaRegistry registry;

  private OpenApiResponseValidator(String json) {
    this.document = JSON.readTree(json);
    if (!document.path("openapi").asString("").startsWith("3.1")) {
      throw new IllegalArgumentException("Expected an OpenAPI 3.1 document");
    }
    SchemaRegistryConfig config =
        SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build();
    this.registry =
        SchemaRegistry.withDefaultDialect(
            Dialects.getOpenApi31(),
            builder -> builder.schemas(Map.of(BASE, json)).schemaRegistryConfig(config));
  }

  /**
   * Creates a validator for an OpenAPI 3.1 document.
   *
   * @param json the document as JSON
   * @return the validator
   * @throws IllegalArgumentException if the text is not an OpenAPI 3.1 document
   */
  public static OpenApiResponseValidator forDocument(String json) {
    return new OpenApiResponseValidator(json);
  }

  /**
   * Returns a validator for the committed contract, {@code docs/api/openapi.json}. The build checks
   * that file against what the application generates, so it is the generated contract.
   *
   * @return the shared validator
   */
  public static OpenApiResponseValidator committedContract() {
    OpenApiResponseValidator validator = committed;
    if (validator == null) {
      synchronized (OpenApiResponseValidator.class) {
        validator = committed;
        if (validator == null) {
          validator = forDocument(read(COMMITTED_CONTRACT));
          committed = validator;
        }
      }
    }
    return validator;
  }

  private static String read(Path path) {
    try {
      return Files.readString(path, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot read the API contract at " + path, e);
    }
  }

  /**
   * Lists every way a response departs from the document. An empty list means it conforms.
   *
   * @param response the response and the request it answered
   * @return one line per problem, each starting with the method, path and status
   */
  public List<String> violations(ObservedResponse response) {
    String label = response.method() + " " + response.path() + " " + response.status();
    List<String> violations = new ArrayList<>();
    Optional<String> operation = findOperation(response.method(), response.path());
    if (operation.isEmpty()) {
      violations.add(
          label
              + ": no operation in the contract matches "
              + response.method()
              + " "
              + response.path());
      return violations;
    }
    Optional<String> declared = findResponse(operation.get(), response.status());
    if (declared.isEmpty()) {
      violations.add(label + ": status " + response.status() + " is not documented");
      return violations;
    }
    String responsePointer = resolve(declared.get());
    checkHeaders(label, responsePointer, response.header(), violations);
    checkContent(label, responsePointer, response, violations);
    return violations;
  }

  /**
   * Finds the operation for a request. A literal path segment wins over a template variable, so
   * {@code /orders/export} matches {@code /orders/export} before {@code /orders/{orderId}}.
   */
  private Optional<String> findOperation(String method, String requestPath) {
    String[] actual = segments(requestPath);
    String verb = method.toLowerCase(Locale.ROOT);
    return document.path("paths").propertyNames().stream()
        .filter(template -> matches(segments(template), actual))
        .sorted(Comparator.comparingLong(OpenApiResponseValidator::variableCount))
        .map(template -> "/paths/" + escape(template))
        .map(pathPointer -> resolve(pathPointer) + "/" + verb)
        .filter(pointer -> !document.at(pointer).isMissingNode())
        .findFirst();
  }

  private static String[] segments(String path) {
    int query = path.indexOf('?');
    String bare = query < 0 ? path : path.substring(0, query);
    return bare.split("/", -1);
  }

  private static boolean matches(String[] template, String[] actual) {
    if (template.length != actual.length) {
      return false;
    }
    for (int i = 0; i < template.length; i++) {
      boolean variable = template[i].startsWith("{") && template[i].endsWith("}");
      if (variable ? actual[i].isEmpty() : !template[i].equals(actual[i])) {
        return false;
      }
    }
    return true;
  }

  private static long variableCount(String template) {
    return template.chars().filter(c -> c == '{').count();
  }

  /** Looks the status up exactly, then by its range ({@code 4XX}), then as {@code default}. */
  private Optional<String> findResponse(String operationPointer, int status) {
    String responses = operationPointer + "/responses";
    return List.of(Integer.toString(status), (status / 100) + "XX", "default").stream()
        .map(key -> responses + "/" + escape(key))
        .filter(pointer -> !document.at(pointer).isMissingNode())
        .findFirst();
  }

  private void checkHeaders(
      String label, String responsePointer, UnaryOperator<String> header, List<String> violations) {
    JsonNode headers = document.at(responsePointer + "/headers");
    for (String name : headers.propertyNames()) {
      String headerPointer = resolve(responsePointer + "/headers/" + escape(name));
      JsonNode definition = document.at(headerPointer);
      String value = header.apply(name);
      if (value == null) {
        if (definition.path("required").asBoolean(false)) {
          violations.add(label + ": required header " + name + " is missing");
        }
        continue;
      }
      if (definition.has("schema")) {
        String schemaPointer = headerPointer + "/schema";
        for (Error error : schema(schemaPointer).validate(headerValue(schemaPointer, value))) {
          violations.add(label + ": header " + name + " " + error.getMessage());
        }
      }
    }
  }

  /** A header value as the JSON type its schema expects, so numbers are checked as numbers. */
  private JsonNode headerValue(String schemaPointer, String value) {
    String type = document.at(resolve(schemaPointer)).path("type").asString("");
    try {
      return switch (type) {
        case "integer", "number" ->
            JSON.readTree(value).isNumber()
                ? JSON.readTree(value)
                : JsonNodeFactory.instance.stringNode(value);
        case "boolean" ->
            "true".equals(value) || "false".equals(value)
                ? JsonNodeFactory.instance.booleanNode(Boolean.parseBoolean(value))
                : JsonNodeFactory.instance.stringNode(value);
        default -> JsonNodeFactory.instance.stringNode(value);
      };
    } catch (JacksonException e) {
      return JsonNodeFactory.instance.stringNode(value);
    }
  }

  private void checkContent(
      String label, String responsePointer, ObservedResponse response, List<String> violations) {
    JsonNode content = document.at(responsePointer + "/content");
    boolean hasBody = !response.body().isEmpty();
    if (content.isMissingNode() || content.isEmpty()) {
      if (hasBody) {
        violations.add(label + ": the contract declares no body, but one was sent");
      }
      return;
    }
    if (!hasBody) {
      violations.add(label + ": the contract declares a body, but none was sent");
      return;
    }
    Optional<MediaType> actual = mediaType(response.contentType());
    if (actual.isEmpty()) {
      violations.add(label + ": Content-Type '" + response.contentType() + "' is not valid");
      return;
    }
    Optional<String> declared = declaredMediaType(content, actual.get());
    if (declared.isEmpty()) {
      violations.add(
          label + ": Content-Type " + actual.get() + " is not one of " + content.propertyNames());
      return;
    }
    String mediaPointer = responsePointer + "/content/" + escape(declared.get());
    if (!isJson(actual.get()) || !document.at(mediaPointer).has("schema")) {
      return;
    }
    JsonNode body;
    try {
      body = JSON.readTree(response.body());
    } catch (JacksonException e) {
      violations.add(label + ": the body is not valid JSON");
      return;
    }
    for (Error error : schema(mediaPointer + "/schema").validate(body)) {
      violations.add(label + ": body " + error);
    }
  }

  private static Optional<MediaType> mediaType(String contentType) {
    if (contentType == null || contentType.isBlank()) {
      return Optional.empty();
    }
    try {
      return Optional.of(MediaType.parseMediaType(contentType));
    } catch (InvalidMediaTypeException e) {
      return Optional.empty();
    }
  }

  /** The declared media type for the response: an exact match first, then a wildcard range. */
  private static Optional<String> declaredMediaType(JsonNode content, MediaType actual) {
    List<String> keys = List.copyOf(content.propertyNames());
    return keys.stream()
        .filter(key -> mediaType(key).filter(actual::equalsTypeAndSubtype).isPresent())
        .findFirst()
        .or(() ->
            keys.stream()
                .filter(key -> mediaType(key).filter(range -> range.includes(actual)).isPresent())
                .findFirst());
  }

  private static boolean isJson(MediaType mediaType) {
    String subtype = mediaType.getSubtype();
    return "json".equals(subtype) || subtype.endsWith("+json");
  }

  private Schema schema(String pointer) {
    return registry.getSchema(SchemaLocation.of(BASE + "#" + encodeFragment(pointer)));
  }

  /** Follows {@code $ref}s inside the document until it reaches the object they name. */
  private String resolve(String pointer) {
    String current = pointer;
    for (int depth = 0; depth < MAX_REF_DEPTH; depth++) {
      JsonNode ref = document.at(current).path("$ref");
      if (!ref.isString()) {
        return current;
      }
      String target = ref.stringValue();
      if (!target.startsWith("#/")) {
        throw new IllegalStateException("Only local references are supported: " + target);
      }
      current = target.substring(1);
    }
    throw new IllegalStateException("Reference chain too long at " + pointer);
  }

  /** Escapes one JSON Pointer reference token (RFC 6901). */
  private static String escape(String token) {
    return token.replace("~", "~0").replace("/", "~1");
  }

  private static String encodeFragment(String pointer) {
    StringBuilder encoded = new StringBuilder(pointer.length());
    for (byte b : pointer.getBytes(StandardCharsets.UTF_8)) {
      char c = (char) (b & 0xFF);
      if (b >= 0 && FRAGMENT_SAFE.indexOf(c) >= 0) {
        encoded.append(c);
      } else {
        encoded.append('%').append(String.format(Locale.ROOT, "%02X", b & 0xFF));
      }
    }
    return encoded.toString();
  }

  /**
   * A response as the validator sees it.
   *
   * @param method the request method, in upper case
   * @param path the request path without the context path
   * @param status the response status
   * @param contentType the response {@code Content-Type}, or {@code null} if there was none
   * @param header looks a response header up by name and returns {@code null} if it is absent
   * @param body the response body as text, empty if there was none
   */
  public record ObservedResponse(
      String method,
      String path,
      int status,
      String contentType,
      UnaryOperator<String> header,
      String body) {}
}
