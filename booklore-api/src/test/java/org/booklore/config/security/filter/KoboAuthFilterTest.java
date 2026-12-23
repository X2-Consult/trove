package org.booklore.config.security.filter;

import org.booklore.mapper.custom.BookLoreUserTransformer;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.model.entity.KoboUserSettingsEntity;
import org.booklore.model.entity.UserPermissionsEntity;
import org.booklore.repository.KoboUserSettingsRepository;
import org.booklore.repository.UserRepository;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class KoboAuthFilterTest {

    @Mock
    private KoboUserSettingsRepository koboUserSettingsRepository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private BookLoreUserTransformer bookLoreUserTransformer;
    @Mock
    private FilterChain chain;

    @InjectMocks
    private KoboAuthFilter filter;

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private MockHttpServletResponse sync(boolean syncEnabled) throws Exception {
        KoboUserSettingsEntity settings = KoboUserSettingsEntity.builder().userId(3L).token("tok").syncEnabled(syncEnabled).build();
        when(koboUserSettingsRepository.findByToken("tok")).thenReturn(Optional.of(settings));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/kobo/tok/v1/library/sync");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain);
        return response;
    }

    @Test
    void tokenStopsWorkingWhenSyncIsTurnedOff() throws Exception {
        MockHttpServletResponse response = sync(false);

        assertThat(response.getStatus()).isEqualTo(401);
        verify(chain, never()).doFilter(any(), any());
        verify(userRepository, never()).findById(anyLong());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void tokenWorksWhileSyncIsOn() throws Exception {
        UserPermissionsEntity permissions = UserPermissionsEntity.builder().permissionSyncKobo(true).build();
        BookLoreUserEntity user = BookLoreUserEntity.builder().id(3L).permissions(permissions).build();
        when(userRepository.findById(3L)).thenReturn(Optional.of(user));
        when(bookLoreUserTransformer.toDTO(user)).thenReturn(BookLoreUser.builder().id(3L).build());

        MockHttpServletResponse response = sync(true);

        assertThat(response.getStatus()).isEqualTo(200);
        verify(chain).doFilter(any(), any());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
    }

    @Test
    void unknownTokenIsRefused() throws Exception {
        when(koboUserSettingsRepository.findByToken("nope")).thenReturn(Optional.empty());
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(new MockHttpServletRequest("GET", "/api/kobo/nope/v1/library/sync"), response, chain);

        assertThat(response.getStatus()).isEqualTo(401);
        verify(chain, never()).doFilter(any(), any());
    }
}
