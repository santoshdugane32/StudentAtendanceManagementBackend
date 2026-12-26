package com.example.attendance.security;

import com.example.attendance.entity.User;
import com.example.attendance.repository.UserRepository;
import com.example.attendance.service.JwtService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

@Slf4j
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String SESSION_EXPIRED_MESSAGE =
            "Your session has expired. Please log in again.";

    private final JwtService jwtService;
    private final SecurityErrorResponseWriter errorResponseWriter;
    private final UserRepository userRepository;

    public JwtAuthenticationFilter(
            JwtService jwtService,
            SecurityErrorResponseWriter errorResponseWriter,
            UserRepository userRepository) {
        this.jwtService = jwtService;
        this.errorResponseWriter = errorResponseWriter;
        this.userRepository = userRepository;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain)
            throws ServletException, IOException {

        String authHeader = request.getHeader("Authorization");

        // No token: continue. Spring Security will protect the endpoint.
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            filterChain.doFilter(request, response);
            return;
        }

        String token = authHeader.substring(7);

        try {
            if (!jwtService.isTokenValid(token)) {
                rejectUnauthorized(request, response);
                return;
            }

            String email = jwtService.extractEmail(token);
            String tokenRole = jwtService.extractRole(token);

            if (email == null || email.isBlank() || tokenRole == null || tokenRole.isBlank()) {
                rejectUnauthorized(request, response);
                return;
            }

            // Fail closed on deleted, disabled, or role-changed accounts.
            // Uses the uniquely indexed users.email lookup.
            Optional<User> optionalUser = userRepository.findByEmailIgnoreCase(email.trim());
            if (optionalUser.isEmpty()) {
                rejectUnauthorized(request, response);
                return;
            }

            User user = optionalUser.get();
            if (!user.isEnabled() || user.getRole() == null
                    || !tokenRole.equals(user.getRole().name())) {
                rejectUnauthorized(request, response);
                return;
            }

            UsernamePasswordAuthenticationToken authentication =
                    new UsernamePasswordAuthenticationToken(
                            user.getEmail(),
                            null,
                            List.of(
                                    new SimpleGrantedAuthority("ROLE_" + user.getRole().name())
                            )
                    );

            SecurityContextHolder.getContext()
                    .setAuthentication(authentication);

        } catch (DataAccessException exception) {
            // Fail closed when the database cannot verify account status.
            log.error("Unable to verify authenticated user status: {}", exception.getClass().getSimpleName());
            SecurityContextHolder.clearContext();
            errorResponseWriter.write(
                    request,
                    response,
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "AUTH_SERVICE_UNAVAILABLE",
                    "Authentication service is temporarily unavailable. Please try again later."
            );
            return;
        } catch (Exception exception) {
            SecurityContextHolder.clearContext();
            errorResponseWriter.write(
                    request,
                    response,
                    HttpStatus.UNAUTHORIZED,
                    "Invalid or expired JWT token"
            );
            return;
        }

        filterChain.doFilter(request, response);
    }

    private void rejectUnauthorized(
            HttpServletRequest request,
            HttpServletResponse response) throws IOException {
        SecurityContextHolder.clearContext();
        errorResponseWriter.write(
                request,
                response,
                HttpStatus.UNAUTHORIZED,
                "SESSION_EXPIRED",
                SESSION_EXPIRED_MESSAGE
        );
    }
}
