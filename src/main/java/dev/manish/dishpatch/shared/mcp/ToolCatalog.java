package dev.manish.dishpatch.shared.mcp;

import io.modelcontextprotocol.modern.server.McpSyncResponse;
import io.modelcontextprotocol.modern.server.feature.McpSyncTool;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.spring.SyncMcpAnnotationProviders;
import org.springframework.ai.mcp.modern.McpSchemaConverter;
import org.springframework.aop.support.AopUtils;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.MethodIntrospector.MetadataLookup;
import org.springframework.core.annotation.AnnotatedElementUtils;

/**
 * Every tool, as each version of the protocol describes it. Spring AI reads the names, titles and
 * schemas from the {@link McpTool} methods; a call goes through {@link ToolMethod} either way.
 */
final class ToolCatalog {

  private final List<Object> beans;
  private final ToolDesk desk;
  private final Map<String, ToolMethod> methods = new HashMap<>();

  /**
   * Reads the tools.
   *
   * @param beans the beans with tool methods
   * @param desk takes the calls
   * @throws IllegalStateException when two tools have one name
   */
  ToolCatalog(List<Object> beans, ToolDesk desk) {
    this.beans = List.copyOf(beans);
    this.desk = desk;
    MetadataLookup<McpTool> annotated =
        method -> AnnotatedElementUtils.findMergedAnnotation(method, McpTool.class);
    for (Object bean : beans) {
      MethodIntrospector.selectMethods(AopUtils.getTargetClass(bean), annotated)
          .forEach((method, tool) -> {
            if (methods.put(tool.name(), new ToolMethod(tool.name(), tool.title(), method, bean))
                != null) {
              throw new IllegalStateException("Two tools are named %s".formatted(tool.name()));
            }
          });
    }
  }

  /**
   * The tools for assistants that speak the version of 2026-07-28.
   *
   * @return the tools
   */
  List<McpSyncTool> current() {
    return SyncMcpAnnotationProviders.modernTools(beans).stream()
        .map(tool -> {
          ToolMethod method = methods.get(tool.definition().name());
          return McpSyncTool.of(
              tool.definition(),
              (context, request) ->
                  McpSyncResponse.result(
                      McpSchemaConverter.toModern(desk.take(method, request.arguments()))));
        })
        .toList();
  }

  /**
   * The tools for assistants that still open with a handshake.
   *
   * @return the tools
   */
  List<SyncToolSpecification> earlier() {
    return SyncMcpAnnotationProviders.statelessToolSpecifications(beans).stream()
        .map(tool -> {
          ToolMethod method = methods.get(tool.tool().name());
          return new SyncToolSpecification(
              tool.tool(), (context, request) -> desk.take(method, request.arguments()));
        })
        .toList();
  }
}
