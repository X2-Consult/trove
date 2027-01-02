package org.booklore.service.user;

import lombok.RequiredArgsConstructor;
import org.booklore.config.security.service.AuthenticationService;
import org.booklore.exception.ApiError;
import org.booklore.mapper.custom.BookLoreUserTransformer;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.request.ChangePasswordRequest;
import org.booklore.model.dto.request.ChangeUserPasswordRequest;
import org.booklore.model.dto.request.UpdateUserSettingRequest;
import org.booklore.model.dto.request.UserUpdateRequest;
import org.booklore.model.dto.settings.UserSettingKey;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.model.entity.LibraryEntity;
import org.booklore.model.entity.UserSettingEntity;
import org.booklore.model.enums.UserPermission;
import org.booklore.config.security.WebSocketSessionRegistry;
import org.booklore.config.security.service.AuthRateLimitService;
import org.booklore.repository.LibraryRepository;
import org.booklore.repository.RefreshTokenRepository;
import org.booklore.util.RequestUtils;
import org.booklore.repository.UserRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.booklore.model.enums.AuditAction;
import org.booklore.service.audit.AuditService;

@Service
@RequiredArgsConstructor
public class UserService {

    private final UserRepository userRepository;
    private final LibraryRepository libraryRepository;
    private final AuthenticationService authenticationService;
    private final PasswordEncoder passwordEncoder;
    private final ObjectMapper objectMapper;
    private final BookLoreUserTransformer bookLoreUserTransformer;
    private final AuditService auditService;
    private final RefreshTokenRepository refreshTokenRepository;
    private final AuthRateLimitService authRateLimitService;
    private final TransactionTemplate transactionTemplate;
    private final WebSocketSessionRegistry webSocketSessionRegistry;

    public List<BookLoreUser> getBookLoreUsers() {
        return userRepository.findAll()
                .stream()
                .map(bookLoreUserTransformer::toDTO)
                .collect(Collectors.toList());
    }

    public BookLoreUser updateUser(Long id, UserUpdateRequest updateRequest) {
        BookLoreUserEntity user = userRepository.findById(id).orElseThrow(() -> ApiError.USER_NOT_FOUND.createException(id));
        user.setName(updateRequest.getName());
        user.setEmail(updateRequest.getEmail());

        if (updateRequest.getPermissions() != null && getMyself().getPermissions().isAdmin()) {
            UserPermission.copyFromRequestToEntity(updateRequest.getPermissions(), user.getPermissions());
            auditService.log(AuditAction.PERMISSIONS_CHANGED, "User", id, "Changed permissions for user: " + user.getUsername());
        }

        if (updateRequest.getAssignedLibraries() != null && getMyself().getPermissions().isAdmin()) {
            List<Long> libraryIds = updateRequest.getAssignedLibraries();
            List<LibraryEntity> updatedLibraries = libraryRepository.findAllById(libraryIds);
            user.setLibraries(updatedLibraries);
        }

        userRepository.save(user);
        auditService.log(AuditAction.USER_UPDATED, "User", id, "Updated user: " + user.getUsername());
        return bookLoreUserTransformer.toDTO(user);
    }

    public void deleteUser(Long id) {
        BookLoreUserEntity userToDelete = userRepository.findById(id).orElseThrow(() -> ApiError.USER_NOT_FOUND.createException(id));
        BookLoreUser currentUser = authenticationService.getAuthenticatedUser();
        boolean isAdmin = currentUser.getPermissions().isAdmin();
        if (!isAdmin) {
            throw ApiError.GENERIC_UNAUTHORIZED.createException("You do not have permission to delete this User");
        }
        if (currentUser.getId().equals(userToDelete.getId())) {
            throw ApiError.SELF_DELETION_NOT_ALLOWED.createException();
        }
        userRepository.delete(userToDelete);
        auditService.log(AuditAction.USER_DELETED, "User", id, "Deleted user: " + userToDelete.getUsername());
    }

    public BookLoreUser getBookLoreUser(Long id) {
        BookLoreUserEntity user = userRepository.findById(id).orElseThrow(() -> ApiError.USER_NOT_FOUND.createException(id));
        return bookLoreUserTransformer.toDTO(user);
    }

    public BookLoreUser getMyself() {
        return authenticationService.getAuthenticatedUser();
    }

    /**
     * Changes the signed-in user's password and ends every other session: their refresh tokens are
     * revoked and access, image and WebSocket tokens issued before now are refused. Returns a new
     * token pair for the session that made the change, so it stays signed in.
     *
     * <p>The password check runs outside the transaction, so a refusal's audit entry isn't rolled
     * back with it; only the change itself is transactional.
     */
    public Map<String, String> changePassword(ChangePasswordRequest changePasswordRequest) {
        BookLoreUser bookLoreUser = authenticationService.getAuthenticatedUser();

        BookLoreUserEntity bookLoreUserEntity = userRepository.findById(bookLoreUser.getId())
                .orElseThrow(() -> ApiError.USER_NOT_FOUND.createException(bookLoreUser.getId()));

        if (bookLoreUserEntity.getPermissions().isPermissionDemoUser()) {
            throw ApiError.DEMO_USER_PASSWORD_CHANGE_NOT_ALLOWED.createException();
        }

        // Counted with sign-in failures: a stolen session mustn't be a way round the login rate limit
        // for guessing the account's password.
        String ip = RequestUtils.getCurrentRequest().getRemoteAddr();
        AuthRateLimitService.Attempt attempt = authRateLimitService.beginOrThrow(AuthRateLimitService.Realm.LOGIN, ip,
                bookLoreUserEntity.getUsername(), changePasswordRequest.getCurrentPassword());
        if (!authenticationService.checkPassword(changePasswordRequest.getCurrentPassword(), bookLoreUserEntity.getPasswordHash())) {
            attempt.failed();
            throw ApiError.PASSWORD_INCORRECT.createException();
        }
        attempt.succeeded();

        if (passwordEncoder.matches(changePasswordRequest.getNewPassword(), bookLoreUserEntity.getPasswordHash())) {
            throw ApiError.PASSWORD_SAME_AS_CURRENT.createException();
        }

        if (!meetsMinimumPasswordRequirements(changePasswordRequest.getNewPassword())) {
            throw ApiError.PASSWORD_TOO_SHORT.createException();
        }

        Long userId = bookLoreUserEntity.getId();
        Map<String, String> tokens = transactionTemplate.execute(status -> {
            BookLoreUserEntity user = userRepository.findById(userId)
                    .orElseThrow(() -> ApiError.USER_NOT_FOUND.createException(userId));
            user.setDefaultPassword(false);
            user.setPasswordHash(passwordEncoder.encode(changePasswordRequest.getNewPassword()));
            revokeSessions(user);
            userRepository.save(user);
            auditService.log(AuditAction.PASSWORD_CHANGED, "User", userId, "Password changed by user: " + user.getUsername());
            return authenticationService.issueTokens(user, null);
        });
        afterSessionsRevoked(userId);
        return tokens;
    }

    /**
     * An admin setting someone's password; every session of theirs ends, as with a self-service
     * change. When admins set their own password this way, the response holds a new token pair for
     * the session that made the change, as {@link #changePassword} does; otherwise it's empty.
     */
    public Map<String, String> changeUserPassword(ChangeUserPasswordRequest request) {
        if (!meetsMinimumPasswordRequirements(request.getNewPassword())) {
            throw ApiError.PASSWORD_TOO_SHORT.createException();
        }
        BookLoreUser caller = authenticationService.getAuthenticatedUser();
        boolean self = caller != null && request.getUserId() != null && request.getUserId().equals(caller.getId());
        Map<String, String> tokens = transactionTemplate.execute(status -> {
            BookLoreUserEntity userEntity = userRepository.findById(request.getUserId())
                    .orElseThrow(() -> ApiError.USER_NOT_FOUND.createException(request.getUserId()));
            userEntity.setPasswordHash(passwordEncoder.encode(request.getNewPassword()));
            revokeSessions(userEntity);
            userRepository.save(userEntity);
            auditService.log(AuditAction.PASSWORD_CHANGED, "User", request.getUserId(), "Password changed for user: " + userEntity.getUsername());
            return self ? authenticationService.issueTokens(userEntity, null) : Map.<String, String>of();
        });
        afterSessionsRevoked(request.getUserId());
        return tokens;
    }

    private void revokeSessions(BookLoreUserEntity user) {
        Instant now = Instant.now();
        user.setCredentialsChangedAt(now);
        refreshTokenRepository.revokeAllForUser(user.getId(), now);
    }

    /** After the change has committed: nothing issued before it may linger in memory or on an open socket. */
    private void afterSessionsRevoked(Long userId) {
        authenticationService.forgetRecentRotations(userId);
        userRepository.findById(userId).ifPresent(user ->
                webSocketSessionRegistry.closeSessionsIssuedBefore(userId, user.getCredentialsChangedAt()));
    }

    public void updateUserSetting(Long userId, UpdateUserSettingRequest request) {
        BookLoreUserEntity user = userRepository.findById(userId).orElseThrow(() -> ApiError.USER_NOT_FOUND.createException(userId));

        String key = request.getKey();
        Object value = request.getValue();

        if (key == null || key.isBlank()) {
            throw ApiError.INVALID_INPUT.createException("Setting key cannot be null or blank.");
        }

        UserSettingKey settingKey;
        try {
            settingKey = UserSettingKey.fromDbKey(key);
        } catch (IllegalArgumentException e) {
            throw ApiError.INVALID_INPUT.createException("Unknown setting key: " + key);
        }

        UserSettingEntity setting = user.getSettings().stream()
                .filter(s -> s.getSettingKey().equals(key))
                .findFirst()
                .orElseGet(() -> {
                    UserSettingEntity newSetting = new UserSettingEntity();
                    newSetting.setUser(user);
                    newSetting.setSettingKey(key);
                    user.getSettings().add(newSetting);
                    return newSetting;
                });

        try {
            String serializedValue;
            if (settingKey.isJson()) {
                serializedValue = objectMapper.writeValueAsString(value);
            } else {
                serializedValue = value.toString();
            }
            setting.setSettingValue(serializedValue);
        } catch (Exception e) {
            throw ApiError.INVALID_INPUT.createException("Could not serialize setting value.");
        }

        userRepository.save(user);
    }

    private boolean meetsMinimumPasswordRequirements(String password) {
        return password != null && password.length() >= 8;
    }
}
