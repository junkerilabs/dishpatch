package dev.manish.dishpatch.shared.mcp;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.mcp.ToolCallLog.Outcome;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.annotation.context.McpSyncRequestContext;
import org.springframework.ai.mcp.annotation.method.tool.AbstractSyncMcpToolMethodCallback;
import org.springframework.ai.mcp.annotation.method.tool.ReturnMode;
import org.springframework.security.access.AccessDeniedException;

/**
 * Calls one tool's method, for either version of the protocol. It replaces Spring AI's own call for
 * one reason: that one answers a failure with the exception's message, which can hold SQL or other
 * internals. Here only a refusal written for people is passed on.
 */
final class ToolMethod
    extends AbstractSyncMcpToolMethodCallback<McpTransportContext, McpSyncRequestContext> {

  static final String OWNERS_ONLY =
      "Only an owner of the restaurant can read this, and this chat was connected by a manager.";
  static final String FAILED =
      "This could not be read just now. Say so instead of guessing, and try again later.";
  static final String BAD_ARGUMENT =
      "An argument is not in the form its description asks for, such as a date like 2026-12-31.";

  private static final Logger log = LoggerFactory.getLogger(ToolMethod.class);

  private final String name;
  private final String title;
  private final Set<String> arguments;

  ToolMethod(String name, String title, Method method, Object tools) {
    super(ReturnMode.STRUCTURED, method, tools);
    this.name = name;
    this.title = title;
    this.arguments =
        Stream.of(method.getParameters()).map(Parameter::getName).collect(Collectors.toSet());
  }

  String name() {
    return name;
  }

  String title() {
    return title;
  }

  /** What an assistant sends beside these is ignored. */
  boolean takes(String argument) {
    return arguments.contains(argument);
  }

  /**
   * Calls the tool as the signed-in person.
   *
   * @param arguments what the assistant sent, already checked against the tool's schema
   * @return the answer, or why there is none
   */
  Told call(Map<String, Object> arguments) {
    Object[] converted;
    try {
      converted = buildMethodArguments(McpTransportContext.EMPTY, arguments, null);
    } catch (RuntimeException unreadable) {
      return new Told(refusal(BAD_ARGUMENT), Outcome.REFUSED);
    }
    try {
      return new Told(
          CallToolResult.builder().structuredContent(ToolAnswer.of(callMethod(converted))).build(),
          Outcome.ANSWERED);
    } catch (DomainException refused) {
      return new Told(refusal(refused.getBody().getDetail()), Outcome.REFUSED);
    } catch (AccessDeniedException refused) {
      return new Told(refusal(OWNERS_ONLY), Outcome.REFUSED);
    } catch (RuntimeException failed) {
      log.atError().addKeyValue("tool", name).setCause(failed).log("Tool failed");
      return new Told(refusal(FAILED), Outcome.FAILED);
    }
  }

  /**
   * Says why there is no answer.
   *
   * @param reason the reason, for the assistant to pass on
   * @return the result
   */
  static CallToolResult refusal(String reason) {
    return CallToolResult.builder()
        .isError(true)
        .addTextContent(PrivateDetails.without(reason))
        .build();
  }

  /**
   * What the assistant is told.
   *
   * @param result the answer, or why there is none
   * @param outcome which of these it is
   */
  record Told(CallToolResult result, Outcome outcome) {}

  @Override
  protected boolean isExchangeOrContextType(Class<?> parameterType) {
    return false;
  }

  @Override
  protected McpSyncRequestContext createRequestContext(
      McpTransportContext context, CallToolRequest request) {
    throw new UnsupportedOperationException("A tool takes only what the assistant sends");
  }

  @Override
  protected McpTransportContext resolveTransportContext(McpTransportContext context) {
    return context;
  }
}
