package org.booklore.controller;

import org.booklore.config.AppProperties;
import org.booklore.config.security.PeerAddressValve;
import org.booklore.config.security.service.AuthenticationService;
import org.booklore.config.security.service.RemoteAuthProxyGuard;
import org.booklore.model.enums.AuditAction;
import org.booklore.service.audit.AuditService;
import jakarta.servlet.http.HttpServletRequest;
import org.booklore.exception.ApiError;
import org.booklore.model.dto.UserCreateRequest;
import org.booklore.model.dto.request.RefreshTokenRequest;
import org.booklore.model.dto.request.UserLoginRequest;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.repository.UserRepository;
import org.booklore.service.user.UserProvisioningService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.validation.Valid;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.Optional;

@Tag(name = "Authentication", description = "Endpoints for user authentication, registration, and token management")
@Slf4j
@AllArgsConstructor
@RestController
@RequestMapping("/api/v1/auth")
public class AuthenticationController {

    private final AppProperties appProperties;
    private final UserProvisioningService userProvisioningService;
    private final AuthenticationService authenticationService;
    private final UserRepository userRepository;
    private final RemoteAuthProxyGuard remoteAuthProxyGuard;
    private final AuditService auditService;

    @Operation(summary = "Register a new user", description = "Register a new user. Only admins can register users.")
    @ApiResponses({
        @ApiResponse(responseCode = "204", description = "User registered successfully"),
        @ApiResponse(responseCode = "403", description = "Forbidden")
    })
    @PostMapping("/register")
    @PreAuthorize("@securityUtil.isAdmin()")
    public ResponseEntity<?> registerUser(
            @Parameter(description = "User registration request") @RequestBody @Valid UserCreateRequest userCreateRequest) {
        userProvisioningService.provisionInternalUser(userCreateRequest);
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "Login user", description = "Authenticate a user and return JWT tokens.")
    @ApiResponse(responseCode = "200", description = "User authenticated successfully")
    @PostMapping("/login")
    public ResponseEntity<Map<String, String>> loginUser(
            @Parameter(description = "User login request") @RequestBody @Valid UserLoginRequest loginRequest) {
        return authenticationService.loginUser(loginRequest);
    }

    @Operation(summary = "Refresh JWT token", description = "Refresh the JWT token using a valid refresh token.")
    @ApiResponse(responseCode = "200", description = "Token refreshed successfully")
    @PostMapping("/refresh")
    public ResponseEntity<Map<String, String>> refreshToken(
            @Parameter(description = "Refresh token request") @Valid @RequestBody RefreshTokenRequest request) {
        return authenticationService.refreshToken(request.getRefreshToken());
    }

    @Operation(summary = "Remote login", description = "Authenticate a user using remote authentication headers.")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "User authenticated successfully"),
        @ApiResponse(responseCode = "403", description = "Remote authentication is disabled")
    })
    @GetMapping("/remote")
    public ResponseEntity<Map<String, String>> loginRemote(
            HttpServletRequest request) {
        if (!appProperties.getRemoteAuth().isEnabled()) {
            throw ApiError.REMOTE_AUTH_DISABLED.createException();
        }
        // The identity headers are only as trustworthy as whoever set them: accept them only from the
        // proxy that authenticates users, never from a client that reached Trove some other way.
        if (!remoteAuthProxyGuard.isFromTrustedProxy(request)) {
            String peer = PeerAddressValve.peerAddress(request);
            if (remoteAuthProxyGuard.firstRefusalInWindow(peer)) {
                log.warn("Remote-Auth: refused a remote login from {}, which isn't in REMOTE_AUTH_TRUSTED_PROXIES. "
                        + "If that's your reverse proxy, add its address there.", peer);
                auditService.log(AuditAction.LOGIN_FAILED, "Remote login refused from untrusted address " + peer);
            } else {
                log.debug("Remote-Auth: refused a remote login from {}", peer);
            }
            throw ApiError.REMOTE_AUTH_UNTRUSTED_SOURCE.createException();
        }

        // getHeader ignores case, as header names do; a map of the headers wouldn't (proxies send
        // "Remote-User", and the lookup used to be by "remote-user", so it never matched).
        String name = request.getHeader(appProperties.getRemoteAuth().getHeaderName());
        String username = request.getHeader(appProperties.getRemoteAuth().getHeaderUser());
        String email = request.getHeader(appProperties.getRemoteAuth().getHeaderEmail());
        String groups = request.getHeader(appProperties.getRemoteAuth().getHeaderGroups());
        log.debug("Remote-Auth: header values present name: {}, username: {}, email: {}, groups: {}",
                name != null, username != null, email != null, groups != null);
        log.debug("Remote-Auth: remote auth settings: {}", appProperties.getRemoteAuth());

        if ((username == null || username.isEmpty()) && (email != null && !email.isEmpty())) {
            log.debug("Remote-Auth: username is empty, trying to find user by email");
            Optional<BookLoreUserEntity> user = userRepository.findByEmail(email);
            if (user.isPresent()) {
                username = user.get().getUsername();
                log.debug("Remote-Auth: found user by email");
            }
        }

        return authenticationService.loginRemote(name, username, email, groups);
    }
}
