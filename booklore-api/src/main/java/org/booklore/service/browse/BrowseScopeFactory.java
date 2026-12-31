package org.booklore.service.browse;

import lombok.RequiredArgsConstructor;
import org.booklore.config.security.service.AuthenticationService;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.Library;
import org.booklore.repository.UserContentRestrictionRepository;
import org.booklore.service.restriction.ContentRestrictionSpecification;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
public class BrowseScopeFactory {

    private final UserContentRestrictionRepository restrictionRepository;
    private final AuthenticationService authenticationService;

    private Set<Long> assignedLibraryIds(BookLoreUser user) {
        if (user.getAssignedLibraries() == null) {
            return Set.of();
        }

        return user.getAssignedLibraries()
                .stream()
                .map(Library::getId)
                .collect(Collectors.toSet());
    }

    public BrowseScope current() {
        BookLoreUser user = authenticationService.getAuthenticatedUser();
        return forUser(user.getId(), user.getPermissions().isAdmin(), assignedLibraryIds(user));
    }

    /** The scope of a user signed in some other way (the Komga API's OPDS accounts, say). */
    public BrowseScope forUser(Long userId, boolean isAdmin, Set<Long> libraryIds) {
        return new BrowseScope(
                userId,
                isAdmin,
                libraryIds,
                isAdmin ? null : ContentRestrictionSpecification.from(restrictionRepository.findByUserId(userId)));
    }
}
