package com.enterprise.erp.shared.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

public class JwtAuthenticationFilter extends OncePerRequestFilter {
    private final JwtService jwtService;

    public JwtAuthenticationFilter(JwtService jwtService) {
        this.jwtService = jwtService;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.startsWith("Bearer ")) {
            chain.doFilter(request, response);
            return;
        }
        try {
            Claims claims = jwtService.parseAndValidate(header.substring(7).trim());
            if (!jwtService.isExpired(claims) && claims.getSubject() != null) {
                List<SimpleGrantedAuthority> authorities = new ArrayList<>();
                addAuthorities(claims.get("roles"), "ROLE_", authorities);
                addAuthorities(claims.get("permissions"), "", authorities);
                request.setAttribute("tenantId", claims.get("tenantId"));
                request.setAttribute("tenantMembershipId", claims.get("membershipId"));
                SecurityContextHolder.getContext().setAuthentication(
                        new UsernamePasswordAuthenticationToken(claims.getSubject(), null, authorities));
            }
        } catch (JwtException | IllegalArgumentException ex) {
            SecurityContextHolder.clearContext();
        }
        chain.doFilter(request, response);
    }

    private static void addAuthorities(Object values, String prefix,
                                       List<SimpleGrantedAuthority> target) {
        if (values instanceof Collection<?> collection) {
            collection.stream().map(String::valueOf).filter(value -> !value.isBlank())
                    .map(value -> prefix.isEmpty() || value.startsWith(prefix) ? value : prefix + value)
                    .map(SimpleGrantedAuthority::new).forEach(target::add);
        }
    }
}
