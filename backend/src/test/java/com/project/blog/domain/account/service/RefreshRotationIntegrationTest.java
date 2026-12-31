package com.project.blog.domain.account.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.*;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.project.blog.domain.account.controller.AuthController;
import com.project.blog.domain.account.entity.Account;
import com.project.blog.domain.account.enums.RoleType;
import com.project.blog.domain.account.repository.AccountRepository;
import com.project.blog.domain.account.repository.RefreshTokenRedisRepository;
import com.project.blog.global.error.handler.GlobalExceptionHandler;
import com.project.blog.global.security.filter.JwtAuthenticationFilter;
import com.project.blog.global.security.jwt.JwtCookieUtil;
import com.project.blog.global.security.jwt.JwtProvider;
import com.project.blog.global.security.jwt.JwtService;
import com.project.blog.global.security.service.AuthenticatedUserService;
import com.project.blog.global.security.service.AuthenticationService;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.http.Cookie;

// 실제 서명, 필터, 컨트롤러, Redis를 사용한다. 회원 DB만 대체하며 기존 Redis에는 연결하지 않는다.
class RefreshRotationIntegrationTest {
    private static Process server;
    private static LettuceConnectionFactory factory;
    private static StringRedisTemplate redis;
    private static final String REDIS_KEY = "refresh_token:71";
    private final java.security.Key key = Keys.secretKeyFor(SignatureAlgorithm.HS256);
    private final JwtProvider provider = new JwtProvider();
    private MockMvc mvc;
    private JwtService jwt;
    private RefreshTokenService refreshTokens;

    @BeforeAll
    static void startRedis() throws Exception {
        String binary = System.getenv("WRITON_TEST_REDIS_SERVER");
        if (binary == null) {
            binary = System.getProperty("os.name").startsWith("Windows")
                    ? "C:/Program Files/Redis/redis-server.exe" : "/usr/bin/redis-server";
            Assumptions.assumeTrue(Files.isExecutable(Path.of(binary)), "Set WRITON_TEST_REDIS_SERVER to redis-server");
        }
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        Path directory = Files.createDirectories(Path.of("build", "test-redis"));
        server = new ProcessBuilder(binary, "--bind", "127.0.0.1", "--port", String.valueOf(port),
                "--dir", directory.toAbsolutePath().toString(), "--appendonly", "no",
                "--dbfilename", "rotation-" + java.util.UUID.randomUUID() + ".rdb")
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        for (int attempt = 0; attempt < 100 && server.isAlive(); attempt++) {
            try (Socket socket = new Socket("127.0.0.1", port)) {
                break;
            } catch (IOException e) {
                Thread.sleep(50);
            }
        }
        assertThat(server.isAlive()).as("isolated redis-server").isTrue();
        factory = new LettuceConnectionFactory("127.0.0.1", port);
        factory.afterPropertiesSet();
        redis = new StringRedisTemplate(factory);
        try (var connection = factory.getConnection()) {
            assertThat(connection.ping()).isEqualTo("PONG");
        }
    }

    @AfterAll
    static void stopRedis() throws InterruptedException {
        try {
            if (factory != null) factory.destroy();
        } finally {
            if (server != null) {
                assertThat(server.destroyForcibly().waitFor(5, TimeUnit.SECONDS)).isTrue();
            }
        }
    }

    @BeforeEach
    void setup() {
        JwtCookieUtil cookies = new JwtCookieUtil();
        ReflectionTestUtils.setField(cookies, "sameSite", "Lax");
        for (Object component : List.of(provider, cookies)) {
            ReflectionTestUtils.setField(component, "accessTokenExpirationSeconds", 120L);
            ReflectionTestUtils.setField(component, "refreshTokenExpirationSeconds", 3600L);
        }
        ReflectionTestUtils.setField(provider, "secretKey", Base64.getEncoder().encodeToString(key.getEncoded()));
        provider.init();
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
        AccountRepository accounts = mock(AccountRepository.class);
        Account user = Account.builder().id(71L).username("tester").password(encoder.encode("test-password"))
                .roleType(RoleType.USER).build();
        when(accounts.findByUsername("tester")).thenReturn(Optional.of(user));
        refreshTokens = new RefreshTokenService(new RefreshTokenRedisRepository(redis));
        jwt = new JwtService(provider, refreshTokens);
        AuthenticationService authentication = new AuthenticationService(new AuthenticatedUserService(accounts), provider, encoder);
        AuthService service = new AuthService(accounts, authentication, jwt, cookies, provider, refreshTokens);
        mvc = MockMvcBuilders.standaloneSetup(new AuthController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .addFilters(new JwtAuthenticationFilter(authentication, cookies, new ObjectMapper().findAndRegisterModules())).build();
    }

    private MockHttpServletResponse login() throws Exception {
        return mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"username":"tester","password":"test-password"}
                    """)).andExpect(status().isOk()).andReturn().getResponse();
    }

    private ResultActions refresh(String token) throws Exception {
        return mvc.perform(post("/api/auth/refresh").cookie(new Cookie("refreshToken", token)));
    }

    private String token(MockHttpServletResponse response, String name) {
        Cookie cookie = response.getCookie(name);
        assertThat(cookie).isNotNull();
        assertThat(cookie.isHttpOnly()).isTrue();
        return cookie.getValue();
    }

    private void rejected(String token) throws Exception {
        refresh(token).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH007"))
                .andExpect(header().doesNotExist("Set-Cookie"));
    }

    @Test
    void rotatesTwiceRejectsReplayAndInvalidatesOnLogout() throws Exception {
        var login = login();
        String first = token(login, "refreshToken");
        String hash = redis.opsForValue().get(REDIS_KEY);
        assertThat(hash).isNotNull().isNotEqualTo(first);
        var response = refresh(first).andExpect(status().isOk()).andReturn().getResponse();
        String second = token(response, "refreshToken");
        assertThat(second).isNotEqualTo(first);
        assertThat(token(response, "accessToken")).isNotEqualTo(token(login, "accessToken"));
        assertThat(redis.opsForValue().get(REDIS_KEY)).isNotNull().isNotEqualTo(hash);
        assertThat(redis.getExpire(REDIS_KEY)).isBetween(3500L, 3600L);
        rejected(first);

        var next = refresh(second).andExpect(status().isOk()).andReturn().getResponse();
        String third = token(next, "refreshToken");
        assertThat(third).isNotIn(first, second);
        rejected(second);
        rejected(first);
        mvc.perform(post("/api/auth/logout").cookie(next.getCookies())).andExpect(status().isOk())
                .andExpect(cookie().maxAge("accessToken", 0)).andExpect(cookie().maxAge("refreshToken", 0));
        assertThat(redis.hasKey(REDIS_KEY)).isFalse();
        rejected(third);
    }

    @Test
    void onlyOneConcurrentRequestCanRotate() throws Exception {
        String first = token(login(), "refreshToken");
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<MockHttpServletResponse> request = () -> {
                start.await();
                return refresh(first).andReturn().getResponse();
            };
            var a = pool.submit(request);
            var b = pool.submit(request);
            start.countDown();
            var results = List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
            assertThat(results).extracting(MockHttpServletResponse::getStatus).containsExactlyInAnyOrder(200, 401);
            for (var result : results) {
                if (result.getStatus() == 200) {
                    refresh(token(result, "refreshToken")).andExpect(status().isOk());
                } else {
                    assertThat(result.getCookies()).isEmpty();
                }
            }
        }
    }

    @Test
    void preservesOAuthLoginAndRejectsSwappedTokenTypes() throws Exception {
        var tokens = jwt.generateTokens("tester", 71L, "OAUTH2");
        rejected(tokens.get("accessToken"));
        mvc.perform(post("/api/auth/logout").cookie(new Cookie("accessToken", tokens.get("refreshToken"))))
                .andExpect(status().isUnauthorized());
        var response = refresh(tokens.get("refreshToken")).andExpect(status().isOk()).andReturn().getResponse();
        assertThat(provider.readAccessToken(token(response, "accessToken")).get("loginMethod")).isEqualTo("OAUTH2");
        assertThat(provider.readRefreshToken(token(response, "refreshToken")).get("loginMethod")).isEqualTo("OAUTH2");
        rejected(tokens.get("refreshToken"));
    }

    @Test
    void aMissingRedisKeyCannotBeRecreatedByRefresh() throws Exception {
        String first = token(login(), "refreshToken");
        redis.delete(REDIS_KEY);
        rejected(first);
        assertThat(redis.hasKey(REDIS_KEY)).isFalse();
    }

    @Test
    void invalidInputsDoNotConsumeTheCurrentSession() throws Exception {
        var cookies = login();
        String current = token(cookies, "refreshToken");
        String expired = Jwts.builder().setSubject("tester").setExpiration(new Date(System.currentTimeMillis() - 10000))
                .signWith(key, SignatureAlgorithm.HS256).compact();
        for (String invalid : List.of(expired, "not-a-jwt")) {
            refresh(invalid).andExpect(status().isUnauthorized()).andExpect(header().doesNotExist("Set-Cookie"));
        }
        mvc.perform(post("/api/auth/logout").cookie(new Cookie("refreshToken", current)))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH003"));
        refresh(current).andExpect(status().isOk());
    }

    @Test
    void loginWorksWithARevokedRefreshCookie() throws Exception {
        String stale = token(login(), "refreshToken");
        refresh(stale).andExpect(status().isOk());
        rejected(stale);
        var response = mvc.perform(post("/api/auth/login").cookie(new Cookie("refreshToken", stale))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"username":"tester","password":"test-password"}
                    """)).andExpect(status().isOk()).andReturn().getResponse();
        refresh(token(response, "refreshToken")).andExpect(status().isOk());
    }

    @Test
    void existingSessionRotatesOnceAndReloginReplacesIt() throws Exception {
        String old = Jwts.builder().setSubject("tester").claim("loginMethod", "LOCAL")
                .setIssuedAt(new Date()).setExpiration(new Date(System.currentTimeMillis() + 3600000))
                .signWith(key, SignatureAlgorithm.HS256).compact();
        refreshTokens.saveRefreshToken(71L, old, 3600);
        var response = refresh(old).andExpect(status().isOk()).andReturn().getResponse();
        rejected(old);
        login();
        rejected(token(response, "refreshToken"));
    }
}
