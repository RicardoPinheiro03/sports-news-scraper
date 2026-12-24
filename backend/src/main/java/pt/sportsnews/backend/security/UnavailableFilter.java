package pt.sportsnews.backend.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.session.web.http.SessionRepositoryFilter;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Answers 503 when the sign-in can't be checked, because the session Redis or the Keycloak keys
 * can't be read. It also ignores that a session has ended while an answer was sent, such as a live
 * stream after a sign-out.
 */
@Component
@Order(SessionRepositoryFilter.DEFAULT_ORDER - 1)
class UnavailableFilter extends OncePerRequestFilter {

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    try {
      chain.doFilter(request, response);
    } catch (IllegalStateException e) {
      // Spring Session has no own exception for this.
      if (!response.isCommitted() || !"Session was invalidated".equals(e.getMessage())) {
        throw e;
      }
    } catch (DataAccessException | AuthenticationServiceException e) {
      if (response.isCommitted()) {
        throw e;
      }
      logger.warn("The sign-in can't be checked: " + e);
      response.resetBuffer();
      Problems.unavailable(response);
    }
  }
}
