package com.project.blog.domain.account.repository;

import java.util.List;
import java.util.concurrent.TimeUnit;

import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Repository;

import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class RefreshTokenRedisRepository {

    private final RedisTemplate<String, String> redisTemplate;
    private static final String KEY_PREFIX = "refresh_token:";

    // 검증과 교체 사이에 다른 갱신이나 로그아웃이 끼어들 수 없도록 한 번에 처리한다.
    private static final DefaultRedisScript<Long> ROTATE = new DefaultRedisScript<>("""
            if redis.call('GET', KEYS[1]) ~= ARGV[1] then
                return 0
            end
            redis.call('SET', KEYS[1], ARGV[2], 'EX', ARGV[3])
            return 1
            """, Long.class);

    public boolean replaceIfCurrent(Long accountId, String currentHash, String nextHash, long ttlSeconds) {
        return Long.valueOf(1).equals(redisTemplate.execute(ROTATE, List.of(generateKey(accountId)),
                currentHash, nextHash, Long.toString(ttlSeconds)));
    }

    public void save(Long accountId, String tokenHash, long expirationSeconds) {
        String key = generateKey(accountId);
        redisTemplate.opsForValue().set(key, tokenHash, expirationSeconds, TimeUnit.SECONDS);
    }

    public void deleteByAccountId(Long accountId) {
        String key = generateKey(accountId);
        redisTemplate.delete(key);
    }

    private String generateKey(Long accountId) {
        return KEY_PREFIX + accountId;
    }
}
