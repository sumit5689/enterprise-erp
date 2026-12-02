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
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.util.Collection;
import java.util.List;
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {
 private final JwtService jwtService;
 public JwtAuthenticationFilter(JwtService jwtService){this.jwtService=jwtService;}
 @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)throws ServletException,IOException{
  String header=request.getHeader(HttpHeaders.AUTHORIZATION);if(header==null||!header.startsWith("Bearer ")){chain.doFilter(request,response);return;}
  try{Claims claims=jwtService.parseAndValidate(header.substring(7).trim());if(!jwtService.isExpired(claims)&&claims.getSubject()!=null){Object raw=claims.get("roles");List<SimpleGrantedAuthority> authorities=raw instanceof Collection<?> roles?roles.stream().map(String::valueOf).map(SimpleGrantedAuthority::new).toList():List.of();SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(claims.getSubject(),null,authorities));}}catch(JwtException|IllegalArgumentException ex){SecurityContextHolder.clearContext();}
  chain.doFilter(request,response);
 }
}
