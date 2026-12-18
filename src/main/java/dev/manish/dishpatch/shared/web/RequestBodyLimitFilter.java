package dev.manish.dishpatch.shared.web;

import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.error.ProblemResponseWriter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Refuses request bodies larger than the limit for their route with a 413 problem.
 *
 * <p>A request that declares a larger {@code Content-Length} is refused before anything reads it,
 * before security too, so an oversized body costs the server nothing. Any other request gets a body
 * that fails once reading passes the limit; the exception handler turns that failure into the same
 * 413.
 *
 * <p>URL-encoded forms are parsed by the servlet container from its own stream, so their limit is
 * {@code server.tomcat.max-http-form-post-size}, set to the same value.
 */
public class RequestBodyLimitFilter extends OncePerRequestFilter {

  /** The configured limits. */
  private final RequestBodyLimits limits;

  /** Writes the 413 problem for refused requests. */
  private final ProblemResponseWriter problems;

  /**
   * Creates the filter.
   *
   * @param properties the configured limits
   * @param problems writes the 413 problem
   */
  public RequestBodyLimitFilter(RequestBodyProperties properties, ProblemResponseWriter problems) {
    this.limits = new RequestBodyLimits(properties);
    this.problems = problems;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    long limit = limits.limitFor(request);
    if (request.getContentLengthLong() > limit) {
      problems.write(
          request,
          response,
          PlatformErrorCode.PAYLOAD_TOO_LARGE,
          RequestBodyTooLargeException.detail(limit));
      return;
    }
    chain.doFilter(new SizeLimitedRequest(request, limit), response);
  }
}
