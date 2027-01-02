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
        AuthRateLimitService.Attempt attempt = authRateLimitService.beginOrThrow(
                AuthRateLimitService.Realm.LOGIN, ip, username, loginRequest.getPassword());

        BookLoreUserEntity user = userRepository.findByUsername(username).orElse(null);

        boolean passwordMatches = user != null && checkPassword(loginRequest.getPassword(), user.getPasswordHash());
        if (user == null) {
            // Same BCrypt work as a wrong password, so response times don't tell which usernames exist.
            passwordEncoder.matches(loginRequest.getPassword(), dummyPasswordHash);
        }
        boolean allowed = passwordMatches
                && (!oidcOnly || (user.getPermissions() != null && user.getPermissions().isPermissionAdmin()));

        if (!allowed) {
            String who = AuthRateLimitService.loggableUsername(username);
            auditService.log(AuditAction.LOGIN_FAILED, user == null
                    ? "Login failed for unknown user: " + who
                    : "Login failed for user: " + who);
            attempt.failed();
            throw oidcOnly ? ApiError.OIDC_ONLY_MODE.createException() : ApiError.INVALID_CREDENTIALS.createException();
        }

        attempt.succeeded();
        return loginUser(user);
    }

    // BCrypt's own output: $2a$, $2b$ or $2y$, a two-digit cost, then 53 characters of salt and hash.
    private static final java.util.regex.Pattern BCRYPT_HASH = java.util.regex.Pattern.compile("^\\$2[aby]?\\$\\d\\d\\$[./A-Za-z0-9]{53}$");

    /**
     * Checks a password against a stored hash with the same cost whatever is stored. Accounts made by
     * OIDC or remote auth hold a placeholder that isn't a BCrypt hash; BCrypt rejects those at once,
     * which would let response times pick out which usernames are such accounts.
     */
    public boolean checkPassword(String rawPassword, String storedHash) {
        if (storedHash == null || !BCRYPT_HASH.matcher(storedHash).matches()) {
            passwordEncoder.matches(rawPassword, dummyPasswordHash);
            return false;
        }
        return passwordEncoder.matches(rawPassword, storedHash);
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

    /**
     * Swaps a refresh token for a new pair. Each token can be redeemed once; but a client that sends
     * the same token twice at once (two browser tabs waking up together) gets the same new pair for
     * both, for {@link #ROTATION_GRACE}, instead of one of them being signed out. Only the pair from
     * that one rotation is handed out again, and it's dropped when the user's sessions are revoked.
     */
    public ResponseEntity<Map<String, String>> refreshToken(String token) {
        String ip = RequestUtils.getCurrentRequest().getRemoteAddr();
        authRateLimitService.checkRefreshRateLimit(ip);

        if (token == null || token.isBlank()) {
            authRateLimitService.recordFailedRefreshAttempt(ip);
            throw ApiError.INVALID_CREDENTIALS.createException("Refresh token not found");
        }
        String tokenHash = RefreshTokenHashes.hash(token);

        Rotation rotation;
        try {
            // Atomic per token: a second request with the same token waits for the first and then
            // gets its result.
            rotation = recentRotations.get(tokenHash, ignored -> rotate(token));
        } catch (org.booklore.exception.APIException e) {
            authRateLimitService.recordFailedRefreshAttempt(ip);
            throw e;
        }

        authRateLimitService.resetRefreshAttempts(ip);
        return ResponseEntity.ok(Map.of(
                "accessToken", rotation.accessToken(),
                "refreshToken", rotation.refreshToken()
        ));
    }

    private Rotation rotate(String token) {
        RefreshTokenEntity storedToken = refreshTokenRepository.findByRawToken(token)
                .orElseThrow(() -> ApiError.INVALID_CREDENTIALS.createException("Refresh token not found"));

        if (storedToken.isRevoked() || storedToken.getExpiryDate().isBefore(Instant.now()) || !jwtUtils.validateToken(token)) {
            throw ApiError.INVALID_CREDENTIALS.createException("Invalid or expired refresh token");
        }

        // Claim the token atomically: of two refreshes racing with it, only one gets a new session.
        if (refreshTokenRepository.revokeIfActive(storedToken.getId(), Instant.now()) != 1) {
            throw ApiError.INVALID_CREDENTIALS.createException("Invalid or expired refresh token");
        }

        BookLoreUserEntity user = storedToken.getUser();
        Map<String, String> tokens = issueTokens(user, sessionLifetimeMs(storedToken, token));
        return new Rotation(user.getId(), tokens.get("accessToken"), tokens.get("refreshToken"));
    }

    /**
     * How long the replacement refresh token lasts: as long as the one it replaces was issued for,
     * so a shorter OIDC session duration (oidc_session_duration_hours) holds across refreshes
     * instead of turning into the 30-day default after the first one.
     */
    private Long sessionLifetimeMs(RefreshTokenEntity storedToken, String token) {
        try {
            java.util.Date issuedAt = jwtUtils.extractClaims(token).getIssuedAt();
            if (issuedAt == null) {
                return null;
            }
            long lifetime = storedToken.getExpiryDate().toEpochMilli() - issuedAt.getTime();
            return lifetime > 0 && lifetime < jwtUtils.getRefreshTokenExpirationMs() ? lifetime : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Forgets any just-rotated pair of the user's, so it isn't handed out again after their sessions end. */
    public void forgetRecentRotations(Long userId) {
        if (userId != null) {
            recentRotations.asMap().values().removeIf(r -> userId.equals(r.userId()));
        }
    }

    private record Rotation(Long userId, String accessToken, String refreshToken) {}

    static final java.time.Duration ROTATION_GRACE = java.time.Duration.ofSeconds(15);

    private final com.github.benmanes.caffeine.cache.Cache<String, Rotation> recentRotations =
            com.github.benmanes.caffeine.cache.Caffeine.newBuilder()
                    .expireAfterWrite(ROTATION_GRACE)
                    .maximumSize(10_000)
                    .build();
}
