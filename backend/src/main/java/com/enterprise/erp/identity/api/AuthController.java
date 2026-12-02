package com.enterprise.erp.identity.api;

import com.enterprise.erp.identity.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    private final AuthService authService;
    private final boolean secureCookie;

    public AuthController(AuthService authService,
                          @Value("${app.auth.refresh-cookie-secure:false}") boolean secureCookie) {
        this.authService = authService;
        this.secureCookie = secureCookie;
    }

    @PostMapping("/login")
    public ResponseEntity<AuthService.AuthResponse> login(@Valid @RequestBody LoginRequest request,
                                                          HttpServletRequest httpRequest,
                                                          HttpServletResponse response) {
        AuthService.TokenPair pair = authService.login(request.email(), request.password(),
                request.tenantSlug(), httpRequest.getRemoteAddr());
        response.addHeader(HttpHeaders.SET_COOKIE, refreshCookie(pair.refreshToken(), pair.refreshExpiresInSeconds()).toString());
        return ResponseEntity.ok(pair.authResponse());
    }

    @PostMapping("/refresh")
    public ResponseEntity<AuthService.AuthResponse> refresh(
            @CookieValue(name = "erp_refresh", required = false) String refreshToken,
            HttpServletResponse response) {
        AuthService.TokenPair pair = authService.refresh(refreshToken);
        response.addHeader(HttpHeaders.SET_COOKIE, refreshCookie(pair.refreshToken(), pair.refreshExpiresInSeconds()).toString());
        return ResponseEntity.ok(pair.authResponse());
    }

    @PostMapping("/logout")
    public ResponseEntity<Map<String, String>> logout(
            @CookieValue(name = "erp_refresh", required = false) String refreshToken,
            HttpServletResponse response) {
        authService.logout(refreshToken);
        response.addHeader(HttpHeaders.SET_COOKIE, refreshCookie("", 0).toString());
        return ResponseEntity.ok(Map.of("message", "Logged out"));
    }

    @GetMapping("/me")
    public ResponseEntity<Map<String, Object>> me(
            org.springframework.security.core.Authentication authentication,
            HttpServletRequest request) {
        if (authentication == null || !authentication.isAuthenticated()) {
            return ResponseEntity.status(401).build();
        }
        var authorities = authentication.getAuthorities().stream()
                .map(org.springframework.security.core.GrantedAuthority::getAuthority).toList();
        return ResponseEntity.ok(Map.of(
                "userId", authentication.getName(),
                "tenantId", String.valueOf(request.getAttribute("tenantId")),
                "membershipId", String.valueOf(request.getAttribute("tenantMembershipId")),
                "roles", authorities.stream().filter(value -> value.startsWith("ROLE_")).toList(),
                "permissions", authorities.stream().filter(value -> !value.startsWith("ROLE_")).toList()
        ));
    }

    private ResponseCookie refreshCookie(String value, long maxAgeSeconds) {
        return ResponseCookie.from("erp_refresh", value)
                .httpOnly(true).secure(secureCookie).sameSite("Lax")
                .path("/api/v1/auth").maxAge(Duration.ofSeconds(Math.max(0, maxAgeSeconds))).build();
    }

    public record LoginRequest(@NotBlank @Email String email,
                               @NotBlank String password,
                               @NotBlank String tenantSlug) {}
}
