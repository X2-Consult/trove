package org.booklore.config.security.service;

import org.booklore.config.AppProperties;
import org.booklore.config.security.JwtUtils;
import org.booklore.exception.APIException;
import org.booklore.model.dto.request.UserLoginRequest;
import org.booklore.model.dto.settings.AppSettings;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.model.entity.RefreshTokenEntity;
import org.booklore.model.entity.UserPermissionsEntity;
import org.booklore.repository.RefreshTokenRepository;
import org.booklore.repository.UserRepository;
import org.booklore.service.appsettings.AppSettingService;
import org.booklore.service.audit.AuditService;
import org.booklore.service.user.DefaultSettingInitializer;
import org.booklore.service.user.UserProvisioningService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuthenticationServiceTest {

    @Mock private AppProperties appProperties;
    @Mock private UserRepository userRepository;
    @Mock private RefreshTokenRepository refreshTokenRepository;
    @Mock private UserProvisioningService userProvisioningService;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private JwtUtils jwtUtils;
    @Mock private DefaultSettingInitializer defaultSettingInitializer;
    @Mock private AuditService auditService;
    private AuthRateLimitService authRateLimitService;
    @Mock private AppSettingService appSettingService;

    @Captor private ArgumentCaptor<RefreshTokenEntity> refreshTokenCaptor;

    private AuthenticationService authenticationService;

    // Shaped like a real BCrypt hash: anything else is treated as a placeholder (OIDC/remote accounts).
    private static final String BCRYPT_LIKE = "$2a$10$" + "a".repeat(53);

    @BeforeEach
    void setUp() {
        authRateLimitService = new AuthRateLimitService(auditService);
        authenticationService = new AuthenticationService(
                appProperties, userRepository, refreshTokenRepository,
                userProvisioningService, passwordEncoder, jwtUtils,
                defaultSettingInitializer, auditService, authRateLimitService, appSettingService
        );
        ReflectionTestUtils.setField(authenticationService, "dummyPasswordHash", "$2a$10$dummy");

        MockHttpServletRequest mockRequest = new MockHttpServletRequest();
        mockRequest.setRemoteAddr("127.0.0.1");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(mockRequest));
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void loginUser_oidcOnlyMode_throwsForNonAdminUser() {
        var appSettings = new AppSettings();
        appSettings.setOidcForceOnlyMode(true);
        when(appSettingService.getAppSettings()).thenReturn(appSettings);

        var permissions = UserPermissionsEntity.builder().permissionAdmin(false).build();
        var user = BookLoreUserEntity.builder().username("regularuser").permissions(permissions).build();
        when(userRepository.findByUsername("regularuser")).thenReturn(Optional.of(user));

        var request = new UserLoginRequest();
        request.setUsername("regularuser");
        request.setPassword("password");

        assertThatThrownBy(() -> authenticationService.loginUser(request))
                .isInstanceOf(APIException.class)
                .hasMessageContaining("password sign-in is disabled");
    }

    @Test
    void loginUser_oidcOnlyMode_throwsForUnknownUser() {
        var appSettings = new AppSettings();
        appSettings.setOidcForceOnlyMode(true);
        when(appSettingService.getAppSettings()).thenReturn(appSettings);
        when(userRepository.findByUsername("unknown")).thenReturn(Optional.empty());

        var request = new UserLoginRequest();
        request.setUsername("unknown");
        request.setPassword("password");

        assertThatThrownBy(() -> authenticationService.loginUser(request))
                .isInstanceOf(APIException.class)
                .hasMessageContaining("password sign-in is disabled");
    }

    @Test
    void loginUser_oidcOnlyMode_allowsAdminUser() {
        var appSettings = new AppSettings();
        appSettings.setOidcForceOnlyMode(true);
        when(appSettingService.getAppSettings()).thenReturn(appSettings);

        var permissions = UserPermissionsEntity.builder().permissionAdmin(true).build();
        var user = BookLoreUserEntity.builder()
                .id(1L)
                .username("admin")
                .passwordHash(BCRYPT_LIKE)
                .permissions(permissions)
                .build();

        when(userRepository.findByUsername("admin")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches(anyString(), anyString())).thenReturn(true);
        when(jwtUtils.generateAccessToken(user)).thenReturn("access-token");
        when(jwtUtils.generateRefreshToken(user)).thenReturn("refresh-token");
        when(refreshTokenRepository.save(any(RefreshTokenEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        var request = new UserLoginRequest();
        request.setUsername("admin");
        request.setPassword("password");

        ResponseEntity<Map<String, String>> response = authenticationService.loginUser(request);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).containsEntry("accessToken", "access-token");
        assertThat(response.getBody()).containsEntry("refreshToken", "refresh-token");
    }

    @Test
    void loginUser_oidcOnlyModeDisabled_proceedsNormally() {
        var appSettings = new AppSettings();
        appSettings.setOidcForceOnlyMode(false);
        when(appSettingService.getAppSettings()).thenReturn(appSettings);

        var permissions = UserPermissionsEntity.builder().permissionAdmin(false).build();
        var user = BookLoreUserEntity.builder()
                .id(2L)
                .username("normaluser")
                .passwordHash(BCRYPT_LIKE)
                .permissions(permissions)
                .build();

        when(userRepository.findByUsername("normaluser")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches(anyString(), anyString())).thenReturn(true);
        when(jwtUtils.generateAccessToken(user)).thenReturn("access-token");
        when(jwtUtils.generateRefreshToken(user)).thenReturn("refresh-token");
        when(refreshTokenRepository.save(any(RefreshTokenEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        var request = new UserLoginRequest();
        request.setUsername("normaluser");
        request.setPassword("password");

        ResponseEntity<Map<String, String>> response = authenticationService.loginUser(request);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).containsEntry("accessToken", "access-token");
    }

    @Test
    void loginUser_withCustomRefreshTokenExpiration_usesCustomValue() {
        long customExpirationMs = 3600000L;
        var user = BookLoreUserEntity.builder()
                .id(3L)
                .username("testuser")
                .build();

        when(jwtUtils.generateAccessToken(user)).thenReturn("access-token");
        when(jwtUtils.generateRefreshToken(user)).thenReturn("refresh-token");
        when(refreshTokenRepository.save(any(RefreshTokenEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        Instant before = Instant.now();
        authenticationService.loginUser(user, customExpirationMs);

        verify(refreshTokenRepository).save(refreshTokenCaptor.capture());
        RefreshTokenEntity saved = refreshTokenCaptor.getValue();
        Instant expectedExpiry = before.plusMillis(customExpirationMs);
        assertThat(saved.getExpiryDate()).isCloseTo(expectedExpiry, within(5, java.time.temporal.ChronoUnit.SECONDS));
    }

    @Test
    void loginUser_withNullCustomExpiration_fallsBackToDefault() {
        var user = BookLoreUserEntity.builder()
                .id(4L)
                .username("testuser")
                .build();

        when(jwtUtils.generateAccessToken(user)).thenReturn("access-token");
        when(jwtUtils.generateRefreshToken(user)).thenReturn("refresh-token");
        when(refreshTokenRepository.save(any(RefreshTokenEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        Instant before = Instant.now();
        authenticationService.loginUser(user, null);

        verify(refreshTokenRepository).save(refreshTokenCaptor.capture());
        RefreshTokenEntity saved = refreshTokenCaptor.getValue();
        Instant expectedExpiry = before.plusMillis(JwtUtils.refreshTokenExpirationMs);
        assertThat(saved.getExpiryDate()).isCloseTo(expectedExpiry, within(5, java.time.temporal.ChronoUnit.SECONDS));
    }

    @Test
    void loginUser_withCustomExpiration_returnsCorrectTokenResponse() {
        var user = BookLoreUserEntity.builder()
                .id(5L)
                .username("testuser")
                .isDefaultPassword(false)
                .build();

        when(jwtUtils.generateAccessToken(user)).thenReturn("my-access-token");
        when(jwtUtils.generateRefreshToken(user)).thenReturn("my-refresh-token");
        when(refreshTokenRepository.save(any(RefreshTokenEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        ResponseEntity<Map<String, String>> response = authenticationService.loginUser(user, 7200000L);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody())
                .containsEntry("accessToken", "my-access-token")
                .containsEntry("refreshToken", "my-refresh-token")
                .containsEntry("isDefaultPassword", "false");
    }

    @Test
    void loginUser_oidcOnlyMode_adminWithWrongPasswordGetsTheSameAnswerAsEveryoneElse() {
        var appSettings = new AppSettings();
        appSettings.setOidcForceOnlyMode(true);
        when(appSettingService.getAppSettings()).thenReturn(appSettings);
        var permissions = UserPermissionsEntity.builder().permissionAdmin(true).build();
        var admin = BookLoreUserEntity.builder().id(1L).username("admin").passwordHash(BCRYPT_LIKE).permissions(permissions).build();
        when(userRepository.findByUsername("admin")).thenReturn(Optional.of(admin));
        when(passwordEncoder.matches("wrong", BCRYPT_LIKE)).thenReturn(false);

        var request = new UserLoginRequest();
        request.setUsername("admin");
        request.setPassword("wrong");

        // Same as a non-admin or unknown user, so the response doesn't reveal who the admins are.
        assertThatThrownBy(() -> authenticationService.loginUser(request))
                .isInstanceOf(APIException.class)
                .hasMessageContaining("password sign-in is disabled");
    }

    @Test
    void loginUser_storesOnlyTheRefreshTokensHash() {
        var user = BookLoreUserEntity.builder().id(6L).username("testuser").build();
        when(jwtUtils.generateAccessToken(user)).thenReturn("access-token");
        when(jwtUtils.generateRefreshToken(user)).thenReturn("refresh-token");
        when(refreshTokenRepository.save(any(RefreshTokenEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        var response = authenticationService.loginUser(user, null);

        verify(refreshTokenRepository).save(refreshTokenCaptor.capture());
        assertThat(refreshTokenCaptor.getValue().getToken())
                .isEqualTo(org.booklore.config.security.RefreshTokenHashes.hash("refresh-token"))
                .isNotEqualTo("refresh-token");
        assertThat(response.getBody()).containsEntry("refreshToken", "refresh-token");
    }

    @Test
    void refreshToken_aTokenAlreadyClaimedByAConcurrentRefreshIsRefused() {
        var user = BookLoreUserEntity.builder().id(8L).username("testuser").build();
        var stored = RefreshTokenEntity.builder().id(30L).user(user).token("hash")
                .expiryDate(Instant.now().plus(Duration.ofDays(1))).revoked(false).build();
        when(refreshTokenRepository.findByRawToken("raw-refresh")).thenReturn(Optional.of(stored));
        when(jwtUtils.validateToken("raw-refresh")).thenReturn(true);
        when(refreshTokenRepository.revokeIfActive(any(), any())).thenReturn(0);

        assertThatThrownBy(() -> authenticationService.refreshToken("raw-refresh"))
                .isInstanceOf(APIException.class);
        verify(jwtUtils, org.mockito.Mockito.never()).generateAccessToken(any());
    }

    @Test
    void refreshToken_issuesANewPairOnceClaimed() {
        var user = BookLoreUserEntity.builder().id(9L).username("testuser").build();
        var stored = RefreshTokenEntity.builder().id(31L).user(user).token("hash")
                .expiryDate(Instant.now().plus(Duration.ofDays(1))).revoked(false).build();
        when(refreshTokenRepository.findByRawToken("raw-refresh")).thenReturn(Optional.of(stored));
        when(jwtUtils.validateToken("raw-refresh")).thenReturn(true);
        when(refreshTokenRepository.revokeIfActive(any(), any())).thenReturn(1);
        when(jwtUtils.generateAccessToken(user)).thenReturn("new-access");
        when(jwtUtils.generateRefreshToken(user)).thenReturn("new-refresh");

        var response = authenticationService.refreshToken("raw-refresh");

        assertThat(response.getBody()).containsEntry("accessToken", "new-access").containsEntry("refreshToken", "new-refresh");
    }

    @Test
    void refreshToken_theSameTokenSentTwiceAtOnceGetsTheSamePair_notASignOut() {
        var user = BookLoreUserEntity.builder().id(10L).username("testuser").build();
        var stored = RefreshTokenEntity.builder().id(32L).user(user).token("hash")
                .expiryDate(Instant.now().plus(Duration.ofDays(1))).revoked(false).build();
        when(refreshTokenRepository.findByRawToken("raw-refresh")).thenReturn(Optional.of(stored));
        when(jwtUtils.validateToken("raw-refresh")).thenReturn(true);
        when(refreshTokenRepository.revokeIfActive(any(), any())).thenReturn(1);
        when(jwtUtils.generateAccessToken(user)).thenReturn("new-access");
        when(jwtUtils.generateRefreshToken(user)).thenReturn("new-refresh");

        var first = authenticationService.refreshToken("raw-refresh");
        var second = authenticationService.refreshToken("raw-refresh");

        assertThat(second.getBody()).isEqualTo(first.getBody());
        verify(refreshTokenRepository, org.mockito.Mockito.times(1)).revokeIfActive(any(), any());
    }

    @Test
    void refreshToken_afterTheUsersSessionsAreRevokedTheGracePairIsGone() {
        var user = BookLoreUserEntity.builder().id(11L).username("testuser").build();
        var stored = RefreshTokenEntity.builder().id(33L).user(user).token("hash")
                .expiryDate(Instant.now().plus(Duration.ofDays(1))).revoked(false).build();
        when(refreshTokenRepository.findByRawToken("raw-refresh")).thenReturn(Optional.of(stored));
        when(jwtUtils.validateToken("raw-refresh")).thenReturn(true);
        when(refreshTokenRepository.revokeIfActive(any(), any())).thenReturn(1, 0);
        when(jwtUtils.generateAccessToken(user)).thenReturn("new-access");
        when(jwtUtils.generateRefreshToken(user)).thenReturn("new-refresh");

        authenticationService.refreshToken("raw-refresh");
        authenticationService.forgetRecentRotations(11L);

        assertThatThrownBy(() -> authenticationService.refreshToken("raw-refresh")).isInstanceOf(APIException.class);
    }

    @Test
    void refreshToken_keepsAShorterSessionLifetime() {
        var user = BookLoreUserEntity.builder().id(12L).username("testuser").build();
        Instant issued = Instant.now().minus(Duration.ofHours(1));
        var stored = RefreshTokenEntity.builder().id(34L).user(user).token("hash")
                .expiryDate(issued.plus(Duration.ofHours(8))).revoked(false).build();
        var claims = io.jsonwebtoken.Jwts.claims().issuedAt(java.util.Date.from(issued)).build();
        when(refreshTokenRepository.findByRawToken("raw-refresh")).thenReturn(Optional.of(stored));
        when(jwtUtils.validateToken("raw-refresh")).thenReturn(true);
        when(jwtUtils.extractClaims("raw-refresh")).thenReturn(claims);
        when(refreshTokenRepository.revokeIfActive(any(), any())).thenReturn(1);
        when(jwtUtils.generateAccessToken(user)).thenReturn("new-access");
        when(jwtUtils.generateRefreshToken(user)).thenReturn("new-refresh");

        authenticationService.refreshToken("raw-refresh");

        verify(refreshTokenRepository).save(refreshTokenCaptor.capture());
        assertThat(refreshTokenCaptor.getValue().getExpiryDate())
                .isCloseTo(Instant.now().plus(Duration.ofHours(8)), within(1, java.time.temporal.ChronoUnit.MINUTES));
    }

    @Test
    void loginUser_placeholderPasswordHashCostsTheSameAsARealOne() {
        var appSettings = new AppSettings();
        when(appSettingService.getAppSettings()).thenReturn(appSettings);
        var oidcUser = BookLoreUserEntity.builder().id(13L).username("oidc-user")
                .passwordHash("OIDC_USER_0b0d8e1a-1111-2222-3333-444455556666").build();
        when(userRepository.findByUsername("oidc-user")).thenReturn(Optional.of(oidcUser));

        var request = new UserLoginRequest();
        request.setUsername("oidc-user");
        request.setPassword("anything");

        assertThatThrownBy(() -> authenticationService.loginUser(request)).isInstanceOf(APIException.class);
        // The dummy hash was checked (as for an unknown user), never the placeholder.
        verify(passwordEncoder).matches("anything", "$2a$10$dummy");
        verify(passwordEncoder, org.mockito.Mockito.never()).matches("anything", oidcUser.getPasswordHash());
    }
}
