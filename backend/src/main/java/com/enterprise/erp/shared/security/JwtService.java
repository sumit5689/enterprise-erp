package com.enterprise.erp.shared.security;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;
@Service
public class JwtService {
 private final SecretKey signingKey;
 public JwtService(@Value("${app.jwt.secret}") String secret){if(secret==null||secret.getBytes(StandardCharsets.UTF_8).length<32)throw new IllegalArgumentException("app.jwt.secret must contain at least 32 UTF-8 bytes");signingKey=Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));}
 public Claims parseAndValidate(String token){return Jwts.parser().verifyWith(signingKey).build().parseSignedClaims(token).getPayload();}
 public boolean isExpired(Claims claims){Date expiration=claims.getExpiration();return expiration==null||expiration.before(new Date());}
}
