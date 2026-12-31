package com.project.blog.global.security.jwt;

import java.util.Map;

import org.springframework.stereotype.Component;

import com.project.blog.domain.account.service.RefreshTokenService;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class JwtService {

    private final JwtProvider jwtProvider;
    private final RefreshTokenService refreshTokenService;

    public Map<String, String> generateTokens(String username, Long accountId, String loginMethod) {
        String accessToken = jwtProvider.createAccessToken(username, loginMethod);
        String refreshToken = jwtProvider.createRefreshToken(username, loginMethod);

        long expirationSeconds = jwtProvider.getRefreshTokenExpirationSeconds();
        refreshTokenService.saveRefreshToken(accountId, refreshToken, expirationSeconds);

        return Map.of(
                "accessToken", accessToken,
                "refreshToken", refreshToken);
    }

    public Map<String, String> rotateTokens(String username, Long accountId, String loginMethod, String current) {
        String access = jwtProvider.createAccessToken(username, loginMethod);
        String next = jwtProvider.createRefreshToken(username, loginMethod);
        refreshTokenService.rotate(accountId, current, next, jwtProvider.getRefreshTokenExpirationSeconds());
        return Map.of("accessToken", access, "refreshToken", next);
    }
}
