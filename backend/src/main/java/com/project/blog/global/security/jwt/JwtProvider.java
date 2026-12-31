package com.project.blog.global.security.jwt;

import java.security.Key;
import java.util.Base64;
import java.util.Date;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.project.blog.global.error.code.ErrorCode;
import com.project.blog.global.error.exception.AuthenticationException;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Component
@RequiredArgsConstructor
@Slf4j
public class JwtProvider {

    @Value("${jwt.access.expiration.seconds}")
    private long accessTokenExpirationSeconds;

    @Value("${jwt.refresh.expiration.seconds}")
    private long refreshTokenExpirationSeconds;

    @Value("${jwt.secret.key}")
    private String secretKey;

    private Key key;

    public long getRefreshTokenExpirationSeconds() {
        return refreshTokenExpirationSeconds;
    }

    @PostConstruct
    public void init() {
        byte[] bytes = Base64.getDecoder().decode(secretKey);
        key = Keys.hmacShaKeyFor(bytes);
    }

    public String createAccessToken(String username, String loginMethod) {
        return createToken(username, loginMethod, accessTokenExpirationSeconds, "access");
    }

    public String createRefreshToken(String username, String loginMethod) {
        return createToken(username, loginMethod, refreshTokenExpirationSeconds, "refresh");
    }

    private String createToken(String username, String loginMethod, long expirationSeconds, String type) {
        Date now = new Date();
        Date expirationTime = new Date(now.getTime() + expirationSeconds * 1000);

        return Jwts.builder()
                .setSubject(username)
                .setId(UUID.randomUUID().toString())
                .claim("tokenType", type)
                .claim("loginMethod", loginMethod)
                .setIssuedAt(now)
                .setExpiration(expirationTime)
                .signWith(key, SignatureAlgorithm.HS256)
                .compact();
    }

    public Claims readRefreshToken(String token) {
        Claims claims = extractClaims(token);
        // 배포 전 쿠키는 종류가 없으므로 Redis에 저장된 해시와 일치할 때만 교체한다.
        if (claims.containsKey("tokenType") && !"refresh".equals(claims.get("tokenType"))) {
            throw new AuthenticationException(ErrorCode.INVALID_REFRESH_TOKEN);
        }
        return claims;
    }

    public Claims readAccessToken(String token) {
        Claims claims = extractClaims(token);
        // 기존 단기 액세스 토큰은 만료까지 허용하되 장기 리프레시 토큰은 거부한다.
        if (!claims.containsKey("tokenType") && claims.getIssuedAt() != null && claims.getExpiration() != null
                && claims.getExpiration().getTime() - claims.getIssuedAt().getTime() <= accessTokenExpirationSeconds * 1000L) {
            return claims;
        }
        if (!"access".equals(claims.get("tokenType"))) {
            throw new AuthenticationException(ErrorCode.INVALID_TOKEN);
        }
        return claims;
    }

    private Claims extractClaims(String token) {
        try {
            return Jwts.parserBuilder().setSigningKey(key).build().parseClaimsJws(token).getBody();
        } catch (JwtException | IllegalArgumentException e) {
            throw new AuthenticationException(ErrorCode.INVALID_TOKEN);
        }
    }
}
