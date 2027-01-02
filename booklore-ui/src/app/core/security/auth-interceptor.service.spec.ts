import {beforeEach, describe, expect, it, vi} from 'vitest';
import {TestBed} from '@angular/core/testing';
import {HttpClient, provideHttpClient, withInterceptors} from '@angular/common/http';
import {HttpTestingController, provideHttpClientTesting} from '@angular/common/http/testing';
import {Router} from '@angular/router';
import {of, throwError} from 'rxjs';
import {AuthInterceptorService} from './auth-interceptor.service';
import {AuthService} from '../../shared/service/auth.service';
import {API_CONFIG} from '../config/api-config';

describe('AuthInterceptorService', () => {
  let http: HttpClient;
  let backend: HttpTestingController;
  let store: {access: string | null; refresh: string | null};
  let authService: {
    getInternalAccessToken: ReturnType<typeof vi.fn>;
    getInternalRefreshToken: ReturnType<typeof vi.fn>;
    internalRefreshToken: ReturnType<typeof vi.fn>;
    saveInternalTokens: ReturnType<typeof vi.fn>;
    logout: ReturnType<typeof vi.fn>;
  };
  const api = (path: string) => `${API_CONFIG.BASE_URL}${path}`;

  beforeEach(() => {
    store = {access: 'old-access', refresh: 'old-refresh'};
    authService = {
      getInternalAccessToken: vi.fn(() => store.access),
      getInternalRefreshToken: vi.fn(() => store.refresh),
      internalRefreshToken: vi.fn(),
      saveInternalTokens: vi.fn((a: string, r: string) => { store.access = a; store.refresh = r; }),
      logout: vi.fn(),
    };
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withInterceptors([AuthInterceptorService])),
        provideHttpClientTesting(),
        {provide: AuthService, useValue: authService},
        {provide: Router, useValue: {navigate: vi.fn()}},
      ]
    });
    http = TestBed.inject(HttpClient);
    backend = TestBed.inject(HttpTestingController);
  });

  it('never sends the access token to another site, even after a 401', () => {
    http.get('https://images.example.com/cover.jpg').subscribe({error: () => {}});

    const req = backend.expectOne('https://images.example.com/cover.jpg');
    expect(req.request.headers.has('Authorization')).toBe(false);
    req.flush('', {status: 401, statusText: 'Unauthorized'});

    backend.expectNone('https://images.example.com/cover.jpg');
    expect(authService.internalRefreshToken).not.toHaveBeenCalled();
  });

  it('retries with a newer stored token instead of refreshing', () => {
    http.get(api('/api/v1/books')).subscribe();

    const first = backend.expectOne(api('/api/v1/books'));
    expect(first.request.headers.get('Authorization')).toBe('Bearer old-access');
    // A password change stored a new pair while this request was in flight.
    store.access = 'new-access';
    first.flush('', {status: 401, statusText: 'Unauthorized'});

    const retry = backend.expectOne(api('/api/v1/books'));
    expect(retry.request.headers.get('Authorization')).toBe('Bearer new-access');
    retry.flush([]);
    expect(authService.internalRefreshToken).not.toHaveBeenCalled();
  });

  it('uses the pair another tab stored when its own refresh loses the race', () => {
    authService.internalRefreshToken.mockImplementation(() => {
      // The other tab won and stored its pair before this one's refresh failed.
      store.access = 'other-tab-access';
      store.refresh = 'other-tab-refresh';
      return throwError(() => ({status: 400}));
    });
    http.get(api('/api/v1/books')).subscribe();

    backend.expectOne(api('/api/v1/books')).flush('', {status: 401, statusText: 'Unauthorized'});

    const retry = backend.expectOne(api('/api/v1/books'));
    expect(retry.request.headers.get('Authorization')).toBe('Bearer other-tab-access');
    retry.flush([]);
    expect(authService.logout).not.toHaveBeenCalled();
  });

  it('refreshes and retries on a 401 with the current token', () => {
    authService.internalRefreshToken.mockReturnValue(of({accessToken: 'fresh-access', refreshToken: 'fresh-refresh'}));
    http.get(api('/api/v1/books')).subscribe();

    backend.expectOne(api('/api/v1/books')).flush('', {status: 401, statusText: 'Unauthorized'});

    const retry = backend.expectOne(api('/api/v1/books'));
    expect(retry.request.headers.get('Authorization')).toBe('Bearer fresh-access');
    retry.flush([]);
  });

  it('does not refresh when a sign-in endpoint itself is refused', () => {
    http.post(api('/api/v1/auth/logout'), {}).subscribe({error: () => {}});

    backend.expectOne(api('/api/v1/auth/logout')).flush('', {status: 401, statusText: 'Unauthorized'});

    expect(authService.internalRefreshToken).not.toHaveBeenCalled();
    expect(authService.logout).not.toHaveBeenCalled();
  });
});
