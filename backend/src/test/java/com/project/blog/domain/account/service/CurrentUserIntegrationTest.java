package com.project.blog.domain.account.service;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.project.blog.domain.account.entity.Account;
import com.project.blog.domain.account.enums.RoleType;
import com.project.blog.domain.account.repository.AccountRepository;
import com.project.blog.domain.profile.entity.Profile;
import com.project.blog.global.security.jwt.JwtProvider;

import jakarta.servlet.http.Cookie;

@SpringBootTest(properties = "jwt.secret.key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
@AutoConfigureMockMvc
class CurrentUserIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JwtProvider jwt;
    @MockitoBean AccountRepository accounts;

    @Test
    void anonymousRequestReturnsUnauthorizedWithoutChangingCookies() throws Exception {
        mvc.perform(get("/api/users/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH004"))
                .andExpect(header().doesNotExist("Set-Cookie"));
        verifyNoInteractions(accounts);
    }

    @Test
    void refreshCookieStillSignalsThatAccessTokenCanBeRenewed() throws Exception {
        mvc.perform(get("/api/users/me")
                .cookie(new Cookie("refreshToken", jwt.createRefreshToken("tester", "LOCAL"))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH003"));
        verifyNoInteractions(accounts);
    }

    @ParameterizedTest
    @ValueSource(strings = {"LOCAL", "OAUTH2"})
    void authenticatedRequestReturnsCurrentUser(String method) throws Exception {
        Account account = Account.builder().id(71L).username("tester").roleType(RoleType.USER)
                .profile(Profile.builder().id(71L).nickname("tester").build()).build();
        when(accounts.findByUsername("tester")).thenReturn(Optional.of(account));

        mvc.perform(get("/api/users/me")
                .cookie(new Cookie("accessToken", jwt.createAccessToken("tester", method))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.username").value("tester"))
                .andExpect(jsonPath("$.data.currentLoginMethod").value(method));
    }
}
