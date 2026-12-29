package dev.manish.dishpatch.identity.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.core.http.converter.OAuth2ErrorHttpMessageConverter;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Turns away what the authorization server doesn't expect from a stranger (KAN-372): a description
 * larger than any program needs, which the server would read into memory whole; a parameter that is
 * sent twice, which its parts would read differently; and a request kept elsewhere ({@code
 * request_uri}), which the checks here would not see.
 */
final class ProgramRequestGuard extends OncePerRequestFilter {

  /** The largest description of a program, with ten addresses of the longest kind. */
  static final int MAX_BODY_BYTES = 16 * 1024;

  private final RequestMatcher registration;
  private final OAuth2ErrorHttpMessageConverter errors = new OAuth2ErrorHttpMessageConverter();

  /**
   * Creates the guard.
   *
   * @param registration where programs describe themselves, in JSON; elsewhere they send forms,
   *     which the web server limits
   */
  ProgramRequestGuard(RequestMatcher registration) {
    this.registration = registration;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    if (registration.matches(request)) {
      byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
      if (body.length > MAX_BODY_BYTES) {
        refuse(response, HttpStatus.CONTENT_TOO_LARGE, "The description is too large");
        return;
      }
      chain.doFilter(new ReadRequest(request, body), response);
      return;
    }
    if (request.getParameterMap().values().stream().anyMatch(values -> values.length > 1)) {
      refuse(response, HttpStatus.BAD_REQUEST, "A parameter is there twice");
      return;
    }
    if (request.getParameter(OAuth2ParameterNames.REQUEST_URI) != null) {
      refuse(response, HttpStatus.BAD_REQUEST, "request_uri is not supported");
      return;
    }
    chain.doFilter(request, response);
  }

  private void refuse(HttpServletResponse response, HttpStatus status, String why)
      throws IOException {
    ServletServerHttpResponse answer = new ServletServerHttpResponse(response);
    answer.setStatusCode(status);
    errors.write(new OAuth2Error(OAuth2ErrorCodes.INVALID_REQUEST, why, null), null, answer);
  }

  /** The request with its body, which was read already. */
  private static final class ReadRequest extends HttpServletRequestWrapper {

    private final ByteArrayInputStream body;

    ReadRequest(HttpServletRequest request, byte[] body) {
      super(request);
      this.body = new ByteArrayInputStream(body);
    }

    @Override
    public ServletInputStream getInputStream() {
      return new ServletInputStream() {
        @Override
        public int read() {
          return body.read();
        }

        @Override
        public int read(byte[] into, int offset, int length) {
          return body.read(into, offset, length);
        }

        @Override
        public boolean isFinished() {
          return body.available() == 0;
        }

        @Override
        public boolean isReady() {
          return true;
        }

        @Override
        public void setReadListener(ReadListener listener) {
          throw new UnsupportedOperationException("The body was read already");
        }
      };
    }
  }
}
