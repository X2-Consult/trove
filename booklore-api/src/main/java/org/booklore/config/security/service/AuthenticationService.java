package org.booklore.config.security.service;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.booklore.config.AppProperties;
import org.booklore.config.security.JwtUtils;
import org.booklore.config.security.RefreshTokenHashes;
import org.booklore.config.security.userdetails.OpdsUserDetails;
import org.booklore.exception.ApiError;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.request.UserLoginRequest;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.model.entity.RefreshTokenEntity;
import org.booklore.model.enums.ProvisioningMethod;
import org.booklore.model.enums.UserPermission;
import org.booklore.repository.RefreshTokenRepository;
import org.booklore.repository.UserRepository;
import org.booklore.service.appsettings.AppSettingService;
import org.booklore.service.user.DefaultSettingInitializer;
import org.booklore.service.user.UserProvisioningService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.booklore.model.enums.AuditAction;
import org.booklore.service.audit.AuditService;
import org.booklore.util.RequestUtils;

@Slf4j
@Service
public class AuthenticationService {

    private String dummyPasswordHash;

    private final AppProperties appProperties;
    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final UserProvisioningService userProvisioningService;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtils jwtUtils;
    private final DefaultSettingInitializer defaultSettingInitializer;
    private final AuditService auditService;
    private final AuthRateLimitService authRateLimitService;
    private final AppSettingService appSettingService;

    public AuthenticationService(
            AppProperties appProperties,
            UserRepository userRepository,
            RefreshTokenRepository refreshTokenRepository,
            UserProvisioningService userProvisioningService,
            PasswordEncoder passwordEncoder,
            JwtUtils jwtUtils,
            DefaultSettingInitializer defaultSettingInitializer,
            AuditService auditService,
            AuthRateLimitService authRateLimitService,
            @Lazy AppSettingService appSettingService
    ) {
        this.appProperties = appProperties;
        this.userRepository = userRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.userProvisioningService = userProvisioningService;
        this.passwordEncoder = passwordEncoder;
        this.jwtUtils = jwtUtils;
        this.defaultSettingInitializer = defaultSettingInitializer;
        this.auditService = auditService;
        this.authRateLimitService = authRateLimitService;
        this.appSettingService = appSettingService;
    }

    @PostConstruct
    void initDummyHash() {
        this.dummyPasswordHash = passwordEncoder.encode("_dummy_placeholder_for_timing_equalization_");
    }

    public BookLoreUser getAuthenticatedUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) {
            return null;
        }
        Object principal = authentication.getPrincipal();
        if (principal instanceof BookLoreUser user) {
            if (user.getId() != null && user.getId() != -1L) {
                defaultSettingInitializer.ensureDefaultSettings(user);
            }
            return user;
        }
        throw new IllegalStateException("Authenticated principal is not of type BookLoreUser");
    }

    public BookLoreUser getSystemUser() {
        return createSystemUser();
    }

    private BookLoreUser createSystemUser() {
        BookLoreUser.UserPermissions permissions = new BookLoreUser.UserPermissions();
        for (UserPermission permission : UserPermission.values()) {
            permission.setInDto(permissions, true);
        }

        return BookLoreUser.builder()
                .id(-1L)
                .username("system")
                .name("System User")
                .email("system@booklore.internal")
                .provisioningMethod(ProvisioningMethod.LOCAL)
                .isDefaultPassword(false)
                .permissions(permissions)
                .assignedLibraries(List.of())
                .userSettings(new BookLoreUser.UserSettings())
                .build();
    }

    public OpdsUserDetails getOpdsUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof OpdsUserDetails opdsUser) {
            return opdsUser;
        }
        throw new IllegalStateException("No OPDS user authenticated");
    }

    public ResponseEntity<Map<String, String>> loginUser(UserLoginRequest loginRequest) {
        // In OIDC-only mode only admins may use a password, but every refusal gives the same answer
        // after the same work: telling "not an admin" apart from "wrong password" would let anyone
        // find out which usernames are admins, and skipping the password check would let them time it.
        boolean oidcOnly = appSettingService.getAppSettings().isOidcForceOnlyMode();

        String ip = RequestUtils.getCurrentRequest().getRemoteAddr();
        String username = loginRequest.getUsername();
        authRateLimitService.checkLoginRateLimit(AuthRateLimitService.Realm.LOGIN, ip, username);

        BookLoreUserEntity user = userRepository.findByUsername(username).orElse(null);

        boolean passwordMatches;
        if (user == null) {
            // Constant-time dummy BCrypt check prevents timing-based user enumeration:
            // without this, unknown-user responses are ~3x faster than wrong-password responses.
            passwordEncoder.matches(loginRequest.getPassword(), dummyPasswordHash);
            passwordMatches = false;
        } else {
            passwordMatches = passwordEncoder.matches(loginRequest.getPassword(), user.getPasswordHash());
        }
        boolean allowed = passwordMatches
                && (!oidcOnly || (user.getPermissions() != null && user.getPermissions().isPermissionAdmin()));

        if (!allowed) {
            auditService.log(AuditAction.LOGIN_FAILED, user == null
                    ? "Login failed for unknown user: " + username
                    : "Login failed for user: " + username);
            authRateLimitService.recordFailedLogin(AuthRateLimitService.Realm.LOGIN, ip, username);
            throw oidcOnly ? ApiError.OIDC_ONLY_MODE.createException() : ApiError.INVALID_CREDENTIALS.createException();
        }

        authRateLimitService.recordSuccessfulLogin(AuthRateLimitService.Realm.LOGIN, ip, username);
        return loginUser(user);
    }

    public ResponseEntity<Map<String, String>> loginRemote(String name, String username, String email, String groups) {
        if (username == null || username.isEmpty()) {
            throw ApiError.GENERIC_BAD_REQUEST.createException("Remote-User header is missing");
        }

        Optional<BookLoreUserEntity> user = userRepository.findByUsername(username);
        if (user.isEmpty() && appProperties.getRemoteAuth().isCreateNewUsers()) {
            user = Optional.of(userProvisioningService.provisionRemoteUserFromHeaders(name, username, email, groups));
        }

        if (user.isEmpty()) {
            throw ApiError.INTERNAL_SERVER_ERROR.createException("User not found and remote user creation is disabled");
        }

        return loginUser(user.get());
    }

    public ResponseEntity<Map<String, String>> loginUser(BookLoreUserEntity user) {
        return loginUser(user, null);
    }

    public ResponseEntity<Map<String, String>> loginUser(BookLoreUserEntity user, Long customRefreshTokenExpirationMs) {
        Map<String, String> tokens = issueTokens(user, customRefreshTokenExpirationMs);
        auditService.log(AuditAction.LOGIN_SUCCESS, "User", user.getId(), "Login successful for user: " + user.getUsername());
        return ResponseEntity.ok(tokens);
    }

    /**
     * A new access and refresh token pair for the user, with the refresh token recorded (as its hash)
     * so it can be redeemed and revoked. Used by sign-in, and by a password change to keep the
     * session that made it.
     */
    public Map<String, String> issueTokens(BookLoreUserEntity user, Long customRefreshTokenExpirationMs) {
        String accessToken = jwtUtils.generateAccessToken(user);
        String refreshToken = jwtUtils.generateRefreshToken(user);

        long expirationMs = customRefreshTokenExpirationMs != null ? customRefreshTokenExpirationMs : jwtUtils.getRefreshTokenExpirationMs();

        RefreshTokenEntity refreshTokenEntity = RefreshTokenEntity.builder()
                .user(user)
                .token(RefreshTokenHashes.hash(refreshToken))
                .expiryDate(Instant.now().plusMillis(expirationMs))
                .revoked(false)
                .build();

        refreshTokenRepository.save(refreshTokenEntity);

        return Map.of(
                "accessToken", accessToken,
                "refreshToken", refreshToken,
                "isDefaultPassword", String.valueOf(user.isDefaultPassword())
        );
    }

    @Transactional
    public ResponseEntity<Map<String, String>> refreshToken(String token) {
        String ip = RequestUtils.getCurrentRequest().getRemoteAddr();
        authRateLimitService.checkRefreshRateLimit(ip);

        RefreshTokenEntity storedToken = refreshTokenRepository.findByRawToken(token).orElseThrow(() -> {
            authRateLimitService.recordFailedRefreshAttempt(ip);
            return ApiError.INVALID_CREDENTIALS.createException("Refresh token not found");
        });

        if (storedToken.isRevoked() || storedToken.getExpiryDate().isBefore(Instant.now()) || !jwtUtils.validateToken(token)) {
            authRateLimitService.recordFailedRefreshAttempt(ip);
            throw ApiError.INVALID_CREDENTIALS.createException("Invalid or expired refresh token");
        }

        // Claim the token atomically: of two refreshes racing with it, only one gets a new session.
        if (refreshTokenRepository.revokeIfActive(storedToken.getId(), Instant.now()) != 1) {
            authRateLimitService.recordFailedRefreshAttempt(ip);
            throw ApiError.INVALID_CREDENTIALS.createException("Invalid or expired refresh token");
        }

        BookLoreUserEntity user = storedToken.getUser();
        Map<String, String> tokens = issueTokens(user, null);

        authRateLimitService.resetRefreshAttempts(ip);

        return ResponseEntity.ok(Map.of(
                "accessToken", tokens.get("accessToken"),
                "refreshToken", tokens.get("refreshToken")
        ));
    }
}
