package dev.manish.dishpatch.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.core.jackson.ModelResolver;
import io.swagger.v3.core.jackson.TypeNameResolver;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.core.ResolvableType;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * No two types share a schema name in the API contract.
 *
 * <p>Springdoc names a schema after the simple name of its class. When two classes in different
 * packages share it, only one of them ends up in the contract, and every endpoint that uses the
 * other is described wrongly. Give one of them its own name with {@code @Schema(name = ...)}.
 */
class ApiSchemaNamesTest {

  @Test
  void everySchemaName_belongsToOneType() {
    SeenNames seen = new SeenNames();
    ModelConverters converters = new ModelConverters();
    converters.addConverter(new ModelResolver(Json.mapper(), seen));

    new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("dev.manish.dishpatch")
            .stream()
            .filter(type -> type.isAnnotatedWith(RestController.class))
            .flatMap(type -> Arrays.stream(type.reflect().getDeclaredMethods()))
            .filter(method -> AnnotatedElementUtils.hasAnnotation(method, RequestMapping.class))
            .forEach(method -> readTypes(method, converters));

    assertThat(seen.types).hasSizeGreaterThan(300);
    seen.types.values().removeIf(types -> types.size() == 1);
    assertThat(seen.types).as("schema names that more than one type has").isEmpty();
  }

  private static void readTypes(Method method, ModelConverters converters) {
    ResolvableType answer = ResolvableType.forMethodReturnType(method);
    Stream.concat(
            Stream.of(answer.toClass() == ResponseEntity.class ? answer.getGeneric() : answer),
            Arrays.stream(method.getParameters())
                .filter(parameter -> parameter.isAnnotationPresent(RequestBody.class))
                .map(body -> ResolvableType.forType(body.getParameterizedType())))
        .forEach(type -> converters.resolveAsResolvedSchema(new AnnotatedType(type.getType())));
  }

  /** Remembers which types each name was given to. */
  private static final class SeenNames extends TypeNameResolver {

    private final Map<String, Set<Class<?>>> types = new HashMap<>();

    @Override
    protected String nameForClass(Class<?> type, Set<Options> options) {
      String name = super.nameForClass(type, options);
      if (type.getName().startsWith("dev.manish.") && !isInlined(type)) {
        types.computeIfAbsent(name, key -> new HashSet<>()).add(type);
      }
      return name;
    }

    /** An enum is written out where it is used, unless it asks for a schema of its own. */
    private static boolean isInlined(Class<?> type) {
      Schema schema = type.getAnnotation(Schema.class);
      return type.isEnum() && (schema == null || !schema.enumAsRef());
    }
  }
}
