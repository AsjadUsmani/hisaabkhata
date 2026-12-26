package com.asjadusmani.hisaabdhara.auth;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.*;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.*;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
class Security {
  @Bean
  PasswordEncoder passwords() {
    return new Pbkdf2PasswordEncoder(
        "", 16, 600000, Pbkdf2PasswordEncoder.SecretKeyFactoryAlgorithm.PBKDF2WithHmacSHA256);
  }

  @Bean
  SecurityFilterChain filterChain(
      HttpSecurity http,
      Sessions sessions,
      @Value("${hd.origin}") String origin,
      @Value("${hd.sandbox}") boolean sandbox)
      throws Exception {
    boolean secure = origin.startsWith("https://");
    if (!secure && !(sandbox && origin.matches("http://(localhost|127[.]0[.]0[.]1):[0-9]+")))
      throw new IllegalArgumentException("HTTPS required outside local sandbox");
    var csrf = new CookieCsrfTokenRepository();
    csrf.setCookieCustomizer(c -> c.httpOnly(true).sameSite("Strict").secure(secure).path("/"));
    csrf.setHeaderName("X-CSRF-Token");
    return http.sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .csrf(
            c ->
                c.csrfTokenRepository(csrf)
                    .ignoringRequestMatchers(
                        "/api/v1/webhooks/payments/**", "/api/v1/webhooks/messages/resend/events"))
        .requestCache(c -> c.disable())
        .exceptionHandling(
            e ->
                e.authenticationEntryPoint((q, p, x) -> problem(p, 401, "SIGN_IN_REQUIRED"))
                    .accessDeniedHandler((q, p, x) -> problem(p, 403, "FORBIDDEN")))
        .authorizeHttpRequests(
            a ->
                a.requestMatchers(
                        "/actuator/health",
                        "/api/v1/public/**",
                        "/api/v1/webhooks/payments/**",
                        "/api/v1/webhooks/messages/resend/events",
                        "/actuator/health/**",
                        "/api/v1/auth/csrf",
                        "/api/v1/auth/passkeys/options",
                        "/api/v1/auth/passkeys/verify",
                        "/api/v1/auth/login",
                        "/api/v1/auth/register",
                        "/api/v1/auth/verify-email",
                        "/api/v1/auth/refresh",
                        "/api/v1/auth/otp/**",
                        "/api/v1/auth/password/**")
                    .permitAll()
                    .anyRequest()
                    .authenticated())
        .addFilterBefore(
            new OncePerRequestFilter() {
              protected void doFilterInternal(
                  HttpServletRequest req, HttpServletResponse res, FilterChain chain)
                  throws IOException, ServletException {
                String path = req.getRequestURI();
                if (path.startsWith("/api/v1/webhooks/payments/")
                    || path.equals("/api/v1/webhooks/messages/resend/events")) {
                  chain.doFilter(req, res);
                  return;
                }
                if (!Set.of("GET", "HEAD", "OPTIONS").contains(req.getMethod())) {
                  if (req.getHeader("Origin") != null && !origin.equals(req.getHeader("Origin"))) {
                    problem(res, 403, "INVALID_ORIGIN");
                    return;
                  }
                  try {
                    UUID.fromString(Objects.toString(req.getHeader("Idempotency-Key"), ""));
                  } catch (IllegalArgumentException e) {
                    problem(res, 400, "KEY_REQUIRED");
                    return;
                  }
                }
                if (path.startsWith("/api/v1/public/")) {
                  res.setHeader("Cache-Control", "private, no-store");
                  res.setHeader("Referrer-Policy", "no-referrer");
                  res.setHeader("X-Robots-Tag", "noindex, nofollow, noarchive");
                  chain.doFilter(req, res);
                  return;
                }
                var actor = sessions.identify(req);
                if (actor.isPresent()) {
                  Actor who = actor.get();
                  if (who.locked()
                      && !Set.of(
                              "/api/v1/auth/unlock",
                              "/api/v1/auth/logout",
                              "/api/v1/auth/csrf",
                              "/api/v1/auth/passkeys/options",
                              "/api/v1/auth/passkeys/verify",
                              "/api/v1/auth/refresh",
                              "/api/v1/auth/login")
                          .contains(path)) {
                    problem(res, 423, "DEVICE_LOCKED");
                    return;
                  }
                  SecurityContextHolder.getContext()
                      .setAuthentication(
                          UsernamePasswordAuthenticationToken.authenticated(who, null, List.of()));
                }
                chain.doFilter(req, res);
              }
            },
            org.springframework.security.web.access.intercept.AuthorizationFilter.class)
        .build();
  }

  static void problem(HttpServletResponse res, int status, String code) throws IOException {
    res.setStatus(status);
    res.setContentType("application/problem+json");
    res.getWriter()
        .write(
            "{\"type\":\"about:blank\",\"title\":\"Request rejected\",\"status\":"
                + status
                + ",\"code\":\""
                + code
                + "\",\"traceId\":\""
                + UUID.randomUUID()
                + "\"}");
  }
}
