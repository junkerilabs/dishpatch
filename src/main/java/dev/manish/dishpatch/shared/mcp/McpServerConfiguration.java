package dev.manish.dishpatch.shared.mcp;

import dev.manish.dishpatch.shared.ratelimit.DatabaseBuckets;
import dev.manish.dishpatch.shared.ratelimit.InMemoryBuckets;
import dev.manish.dishpatch.shared.ratelimit.RateLimitBuckets;
import dev.manish.dishpatch.shared.security.RateLimitProperties;
import io.micrometer.core.instrument.MeterRegistry;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.modern.server.feature.McpSyncToolRepository;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.transport.DefaultServerTransportSecurityValidator;
import io.modelcontextprotocol.spec.McpSchema.Implementation;
import io.modelcontextprotocol.spec.McpSchema.ServerCapabilities;
import java.util.List;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.modern.InMemorySyncToolRepository;
import org.springframework.ai.mcp.server.common.autoconfigure.annotations.McpServerAnnotationScannerAutoConfiguration.ServerMcpAnnotatedBeans;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerModernProperties;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerProperties;
import org.springframework.ai.mcp.server.webmvc.transport.WebMvcModernServerTransport;
import org.springframework.ai.mcp.server.webmvc.transport.WebMvcStatelessServerTransport;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * The server for chat assistants, on both versions of the protocol they speak (ADR 0020). Spring
 * AI's auto-configuration serves the version of 2026-07-28 from {@code spring.ai.mcp.server.*}.
 * This adds what it leaves out: the same tools at the same address for assistants that still open
 * with a handshake (2025-11-25 and before). Neither keeps a session, so any instance answers any
 * call.
 */
@Configuration(proxyBeanMethods = false)
class McpServerConfiguration {

  /** Names the version from the second request on, and since 2026-07-28 from the first. */
  static final String VERSION_HEADER = "MCP-Protocol-Version";

  /**
   * Takes the calls of every tool.
   *
   * @param limits how many calls a connection may make
   * @param databaseBuckets counts them for every instance together, when configured
   * @param calls keeps what was asked for
   * @param meters counts and times the calls
   * @return the desk
   */
  @Bean
  ToolDesk toolDesk(
      RateLimitProperties limits,
      ObjectProvider<DatabaseBuckets> databaseBuckets,
      ToolCallLog calls,
      MeterRegistry meters) {
    RateLimitProperties.Limit limit = limits.program();
    return new ToolDesk(
        limits.shared() ? databaseBuckets.getObject() : new InMemoryBuckets(limit.period()),
        RateLimitBuckets.evenly(limit.capacity(), limit.period()),
        calls,
        meters);
  }

  /**
   * Every tool of every module.
   *
   * @param beans the beans with tool methods
   * @param desk takes the calls
   * @return the tools
   */
  @Bean
  ToolCatalog toolCatalog(ServerMcpAnnotatedBeans beans, ToolDesk desk) {
    return new ToolCatalog(beans.getBeansByAnnotation(McpTool.class), desk);
  }

  /**
   * The tools of the current version, instead of the auto-configured ones, for {@link ToolMethod}.
   *
   * @param catalog every tool
   * @return the tools
   */
  @Bean
  McpSyncToolRepository currentTools(ToolCatalog catalog) {
    return InMemorySyncToolRepository.builder().tools(catalog.current()).build();
  }

  /**
   * Serves both versions at one address. The bean's name replaces the auto-configured route.
   *
   * @param current serves the current version
   * @param catalog every tool
   * @param server the server's name and what it says about itself
   * @param settings its address and limits
   * @param jsonMapper reads and writes the protocol's messages
   * @return the route
   */
  @Bean
  RouterFunction<ServerResponse> webMvcModernServerRouterFunction(
      WebMvcModernServerTransport current,
      ToolCatalog catalog,
      McpServerProperties server,
      McpServerModernProperties settings,
      @Qualifier("mcpServerJsonMapper") JsonMapper jsonMapper) {
    McpJsonMapper messages = new JacksonMcpJsonMapper(jsonMapper);
    WebMvcStatelessServerTransport earlier =
        WebMvcStatelessServerTransport.builder()
            .jsonMapper(messages)
            .messageEndpoint(settings.getMcpEndpoint())
            .maxRequestSize(Math.toIntExact(settings.getMaxRequestSize().toBytes()))
            // Like the current version's default: a page in a browser is never let in.
            .securityValidator(DefaultServerTransportSecurityValidator.builder().build())
            .build();
    McpServer.sync(earlier)
        .serverInfo(Implementation.builder(server.getName(), server.getVersion()).build())
        .instructions(server.getInstructions())
        .capabilities(ServerCapabilities.builder().tools(false).build())
        .tools(catalog.earlier())
        .immediateExecution(true)
        .build();
    List<String> versions = earlier.protocolVersions();
    return RouterFunctions.nest(
            request -> speaksEarlier(request, versions), earlier.getRouterFunction())
        .and(current.getRouterFunction());
  }

  /** A handshake names no version in its headers; everything after it names the one agreed on. */
  private static boolean speaksEarlier(ServerRequest request, List<String> versions) {
    String version = request.headers().firstHeader(VERSION_HEADER);
    return version == null || versions.contains(version);
  }
}
