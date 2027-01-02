package org.booklore.config.security.oidc;

import com.nimbusds.jwt.JWTClaimsSet;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.config.security.service.AuthenticationService;
import org.booklore.exception.ApiError;
import org.booklore.model.dto.settings.OidcAutoProvisionDetails;
import org.booklore.model.dto.settings.OidcProviderDetails;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.model.entity.OidcSessionEntity;
import org.booklore.model.enums.AuditAction;
import org.booklore.model.enums.ProvisioningMethod;
import org.booklore.repository.OidcSessionRepository;
import org.booklore.repository.UserRepository;
import org.booklore.service.appsettings.AppSettingService;
import org.booklore.service.audit.AuditService;
import org.booklore.service.oidc.OidcGroupMappingService;
import org.booklore.service.user.UserProvisioningService;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jakarta.servlet.http.HttpServletRequest;

import java.net.URI;
import java.text.ParseException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;

@Slf4j
@Service
@AllArgsConstructor
public class OidcAuthService {

    private static final String MOBILE_SCHEME = "booklore://";
    private static final String OAUTH2_CALLBACK_PATH = "/oauth2-callback";

    private final AppSettingService appSettingService;
    private final OidcTokenClient oidcTokenClient;
    private final OidcTokenValidator oidcTokenValidator;
    private final OidcClaimExtractor oidcClaimExtractor;
    private final UserRepository userRepository;
    private final UserProvisioningService userProvisioningService;
    private final AuthenticationService authenticationService;
    private final OidcSessionRepository oidcSessionRepository;
    private final OidcGroupMappingService oidcGroupMappingService;
    private final AuditService auditService;

    private static final ConcurrentMap<String, ReentrantLock> userLocks = new ConcurrentHashMap<>();

    @Transactional
    public ResponseEntity<Map<String, String>> exchangeCodeForTokens(
            String code,
            String codeVerifier,
            String redirectUri,
            String nonce,
            HttpServletRequest httpRequest
    ) {
        if (!appSettingService.getAppSettings().isOidcEnabled()) {
            throw ApiError.FORBIDDEN.createException("OIDC is not enabled");
        }

        OidcProviderDetails providerDetails = appSettingService.getAppSettings().getOidcProviderDetails();
        if (providerDetails == null || providerDetails.getIssuerUri() == null) {
            throw ApiError.FORBIDDEN.createException("OIDC is not properly configured");
        }

        validateRedirectUri(redirectUri, httpRequest);

        var tokenResponse = oidcTokenClient.exchangeAuthorizationCode(code, codeVerifier, redirectUri, providerDetails);

        String idToken = tokenResponse.idToken();
        if (idToken == null) {
            throw ApiError.OIDC_INVALID_TOKEN.createException("No ID token received from OIDC provider");
        }

        var claims = oidcTokenValidator.validateIdToken(
                idToken,
                providerDetails.getIssuerUri(),
                providerDetails.getClientId(),
                nonce,
                tokenResponse.accessToken()
        );

        Map<String, Object> userInfo = Map.of();
        if (tokenResponse.accessToken() != null) {
            userInfo = oidcTokenClient.fetchUserInfo(tokenResponse.accessToken(), providerDetails.getIssuerUri());
        }

        var userClaims = oidcClaimExtractor.extractClaims(claims, providerDetails.getClaimMapping(), userInfo);
        log.info("OIDC login: authenticating user '{}'", userClaims.username());

        BookLoreUserEntity user = findOrProvisionUser(userClaims, providerDetails.getIssuerUri());

        persistOidcSession(user, userClaims.subject(), providerDetails.getIssuerUri(), tokenResponse, idToken, claims);

        String durationStr = appSettingService.getSettingValue("oidc_session_duration_hours");
        ResponseEntity<Map<String, String>> response;
        if (durationStr != null && !durationStr.isBlank()) {
            try {
                long durationMs = Long.parseLong(durationStr) * 3_600_000L;
                response = authenticationService.loginUser(user, durationMs);
            } catch (NumberFormatException e) {
                log.warn("Invalid OIDC session duration setting: {}", durationStr);
                response = authenticationService.loginUser(user);
            }
        } else {
            response = authenticationService.loginUser(user);
        }

        auditService.log(AuditAction.OIDC_LOGIN_SUCCESS, "User", user.getId(), "OIDC login successful for user: " + user.getUsername());
        return response;
    }

    private void validateRedirectUri(String redirectUri, HttpServletRequest httpRequest) {
        if (redirectUri == null || redirectUri.isBlank()) {
            throw ApiError.OIDC_INVALID_REDIRECT_URI.createException();
        }

        if (redirectUri.startsWith(MOBILE_SCHEME)) {
            if (!redirectUri.equals(MOBILE_SCHEME + "oauth2-callback")) {
                throw ApiError.OIDC_INVALID_REDIRECT_URI.createException();
            }
            return;
        }

        try {
            URI uri = URI.create(redirectUri);
            String scheme = uri.getScheme();
            if (!"https".equals(scheme) && !"http".equals(scheme)) {
                throw ApiError.OIDC_INVALID_REDIRECT_URI.createException();
            }
            if (uri.getPath() == null || !uri.getPath().endsWith(OAUTH2_CALLBACK_PATH)) {
                throw ApiError.OIDC_INVALID_REDIRECT_URI.createException();
            }

            String redirectOrigin = scheme + "://" + uri.getHost()
                    + (uri.getPort() != -1 && uri.getPort() != 443 && uri.getPort() != 80
                       ? ":" + uri.getPort() : "");
            String requestOrigin = resolveRequestOrigin(httpRequest);
            if (requestOrigin != null && !requestOrigin.equals(redirectOrigin)) {
                log.warn("OIDC redirect URI origin mismatch: redirect={}, request={}", redirectOrigin, requestOrigin);
                throw ApiError.OIDC_INVALID_REDIRECT_URI.createException();
            }
        } catch (IllegalArgumentException e) {
            throw ApiError.OIDC_INVALID_REDIRECT_URI.createException();
        }
    }

    private String resolveRequestOrigin(HttpServletRequest request) {
        String origin = request.getHeader("Origin");
        if (origin != null && !origin.isBlank()) {
            return origin.replaceAll("/+$", "");
        }
        String scheme = request.getScheme();
        String host = request.getServerName();
        int port = request.getServerPort();
        if ((port == 80 && "http".equals(scheme)) || (port == 443 && "https".equals(scheme))) {
            return scheme + "://" + host;
        }
        return scheme + "://" + host + ":" + port;
    }

    public void validateAppRedirectUri(String appRedirectUri) {
        if (appRedirectUri == null || !appRedirectUri.startsWith(MOBILE_SCHEME)) {
            throw ApiError.OIDC_INVALID_REDIRECT_URI.createException();
        }
    }

    private void persistOidcSession(BookLoreUserEntity user, String subject, String issuer,
                                    OidcTokenClient.TokenResponse tokenResponse, String rawIdToken,
                                    JWTClaimsSet claims) {
        String sessionId = null;
        try {
            sessionId = claims.getStringClaim("sid");
        } catch (ParseException e) {
            log.debug("No 'sid' claim in ID token");
        }

        var session = OidcSessionEntity.builder()
                .user(user)
                .oidcSubject(subject)
                .oidcIssuer(issuer)
                .oidcSessionId(sessionId)
                .idTokenHint(rawIdToken)
                .build();

        oidcSessionRepository.save(session);
        log.debug("Persisted OIDC session for user '{}' (subject: {})", user.getUsername(), subject);
    }

    /**
     * The account this OIDC identity signs in to. An identity is bound to an account by its issuer
     * and subject, the only claims the user can't choose. The username claim (preferred_username by
     * default) is often one users set themselves, so it is never enough on its own to sign in to an
     * existing account: see {@link #canLink}.
     */
    private BookLoreUserEntity findOrProvisionUser(OidcClaimExtractor.OidcUserClaims userClaims, String issuerUri) {
        OidcAutoProvisionDetails provisionDetails = appSettingService.getAppSettings().getOidcAutoProvisionDetails();
        boolean autoProvision = provisionDetails != null && provisionDetails.isEnableAutoProvisioning();
        boolean allowLocalLinking = provisionDetails != null && provisionDetails.isAllowLocalAccountLinking();

        var bound = userRepository.findByOidcIssuerAndOidcSubject(issuerUri, userClaims.subject());
        if (bound.isPresent()) {
            return syncExistingUser(bound.get(), userClaims, issuerUri);
        }

        var sameName = userRepository.findByUsername(userClaims.username());
        if (sameName.isPresent()) {
            return linkOrRefuse(sameName.get(), userClaims, issuerUri, allowLocalLinking);
        }

        if (!autoProvision) {
            log.warn("OIDC user '{}' not found and auto-provisioning is disabled", userClaims.username());
            throw ApiError.OIDC_USER_NOT_PROVISIONED.createException(userClaims.username());
        }

        ReentrantLock lock = userLocks.computeIfAbsent(userClaims.username(), _ -> new ReentrantLock());
        lock.lock();
        try {
            // Another login may have created or bound the account while this one waited; the same
            // rules apply to whatever it finds.
            var boundNow = userRepository.findByOidcIssuerAndOidcSubject(issuerUri, userClaims.subject());
            if (boundNow.isPresent()) {
                return syncExistingUser(boundNow.get(), userClaims, issuerUri);
            }
            var sameNameNow = userRepository.findByUsername(userClaims.username());
            if (sameNameNow.isPresent()) {
                return linkOrRefuse(sameNameNow.get(), userClaims, issuerUri, allowLocalLinking);
            }

            log.info("OIDC: provisioning new user '{}'", userClaims.username());
            BookLoreUserEntity newUser = userProvisioningService.provisionOidcUser(
                    userClaims.username(),
                    userClaims.email(),
                    userClaims.name(),
                    userClaims.subject(),
                    issuerUri,
                    userClaims.pictureUrl(),
                    provisionDetails
            );
            oidcGroupMappingService.syncUserGroups(newUser, userClaims.groups());
            auditService.log(AuditAction.OIDC_USER_PROVISIONED, "User", newUser.getId(),
                    "OIDC auto-provisioned user: " + newUser.getUsername());
            return newUser;
        } finally {
            lock.unlock();
        }
    }

    private BookLoreUserEntity linkOrRefuse(BookLoreUserEntity user, OidcClaimExtractor.OidcUserClaims userClaims,
                                            String issuerUri, boolean allowLocalLinking) {
        if (!canLink(user, userClaims, issuerUri, allowLocalLinking)) {
            // Audited by the controller, outside this transaction: an entry written here would be
            // rolled back with it.
            log.warn("OIDC login refused: identity (subject {}) claims username '{}', which belongs to an account it can't be linked to",
                    userClaims.subject(), userClaims.username());
            throw ApiError.OIDC_ACCOUNT_NOT_LINKABLE.createException(userClaims.username());
        }
        return linkExistingUser(user, userClaims, issuerUri);
    }

    /**
     * Whether an OIDC identity whose issuer and subject aren't bound to any account may sign in to
     * the existing account with the same username.
     * <ul>
     *   <li>An account bound to this provider (same issuer, ignoring trailing slashes) is only ever
     *       for the subject it's bound to. Subjects are only unique per issuer, so a matching
     *       subject from another issuer proves nothing.</li>
     *   <li>Any other account (never bound, bound before subjects were stored, or bound to a provider
     *       that's no longer configured) is linked only when the provider has verified the
     *       identity's email and it matches the account's. A local or remote account also needs
     *       account linking enabled; one that OIDC created doesn't, since signing in with OIDC is
     *       what it's for. Without the email check, anyone able to pick their own username at the
     *       provider could sign in as the account with that name, including the admin.</li>
     * </ul>
     */
    static boolean canLink(BookLoreUserEntity user, OidcClaimExtractor.OidcUserClaims userClaims, String issuerUri,
                           boolean allowLocalLinking) {
        String boundSubject = user.getOidcSubject();
        if (boundSubject != null && !boundSubject.isBlank()) {
            String boundIssuer = user.getOidcIssuer();
            boolean sameIssuer = boundIssuer == null || boundIssuer.isBlank()
                    || normalizeIssuer(boundIssuer).equals(normalizeIssuer(issuerUri));
            if (sameIssuer) {
                return boundSubject.equals(userClaims.subject());
            }
        }
        boolean verifiedEmailMatches = userClaims.emailVerified()
                && userClaims.email() != null
                && user.getEmail() != null
                && userClaims.email().trim().equalsIgnoreCase(user.getEmail().trim());
        if (!verifiedEmailMatches) {
            return false;
        }
        return user.getProvisioningMethod() == ProvisioningMethod.OIDC || allowLocalLinking;
    }

    private static String normalizeIssuer(String issuer) {
        return issuer == null ? "" : issuer.trim().replaceAll("/+$", "");
    }

    /** Binds the account to this identity, so later logins find it by issuer and subject. */
    private BookLoreUserEntity linkExistingUser(BookLoreUserEntity user, OidcClaimExtractor.OidcUserClaims userClaims, String issuerUri) {
        boolean rebound = user.getProvisioningMethod() != ProvisioningMethod.OIDC
                || !java.util.Objects.equals(user.getOidcSubject(), userClaims.subject())
                || !java.util.Objects.equals(user.getOidcIssuer(), issuerUri);
        if (rebound) {
            log.info("OIDC login: linking user '{}' (was {}, subject {}) to OIDC identity (subject {})",
                    user.getUsername(), user.getProvisioningMethod(), user.getOidcSubject(), userClaims.subject());
            user.setProvisioningMethod(ProvisioningMethod.OIDC);
            user.setOidcSubject(userClaims.subject());
            user.setOidcIssuer(issuerUri);
            userRepository.save(user);
            auditService.log(AuditAction.OIDC_ACCOUNT_LINKED, "User", user.getId(),
                    "Account linked to OIDC identity for user: " + user.getUsername());
        }
        return syncExistingUser(user, userClaims, issuerUri);
    }

    private BookLoreUserEntity syncExistingUser(BookLoreUserEntity user, OidcClaimExtractor.OidcUserClaims userClaims, String issuerUri) {
        boolean changed = false;

        if (userClaims.email() != null && !userClaims.email().equals(user.getEmail())) {
            user.setEmail(userClaims.email());
            changed = true;
        }
        if (userClaims.name() != null && !userClaims.name().equals(user.getName())) {
            user.setName(userClaims.name());
            changed = true;
        }
        if (userClaims.pictureUrl() != null && !userClaims.pictureUrl().equals(user.getAvatarUrl())) {
            user.setAvatarUrl(userClaims.pictureUrl());
            changed = true;
        }
        if ((user.getOidcSubject() == null || user.getOidcSubject().isBlank()) && userClaims.subject() != null) {
            user.setOidcSubject(userClaims.subject());
            changed = true;
        }
        if ((user.getOidcIssuer() == null || user.getOidcIssuer().isBlank()) && issuerUri != null) {
            user.setOidcIssuer(issuerUri);
            changed = true;
        }

        if (changed) {
            log.info("OIDC sync: saving updated user '{}'", user.getUsername());
            userRepository.save(user);
        }

        oidcGroupMappingService.syncUserGroups(user, userClaims.groups());
        return user;
    }
}
