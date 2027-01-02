import {HttpErrorResponse, HttpEvent, HttpHandlerFn, HttpInterceptorFn, HttpRequest} from '@angular/common/http';
import {inject} from '@angular/core';
import {Router} from '@angular/router';
import {catchError, filter, switchMap, take} from 'rxjs/operators';
import {BehaviorSubject, Observable, throwError} from 'rxjs';
import {AuthService} from '../../shared/service/auth.service';
import {API_CONFIG} from '../config/api-config';

const SIGN_IN_ENDPOINTS = ['/api/v1/auth/login', '/api/v1/auth/refresh', '/api/v1/auth/logout', '/api/v1/auth/remote', '/api/v1/auth/oidc/'];

export const AuthInterceptorService: HttpInterceptorFn = (req, next: HttpHandlerFn) => {
  const authService = inject(AuthService);
  const router = inject(Router);

  const token = authService.getInternalAccessToken();
  const isApiRequest = req.url.startsWith(`${API_CONFIG.BASE_URL}/api/`);

  const authReq = (token && isApiRequest) ? req.clone({ setHeaders: { Authorization: `Bearer ${token}` } }) : req;

  return next(authReq).pipe(
    catchError((error: HttpErrorResponse) => {
      // Only Trove's own API: retrying anything else would send the access token to another site.
      // Not the sign-in endpoints themselves: a refused logout or refresh mustn't start another
      // refresh, which would fail and log out again, round and round.
      const isAuthEndpoint = SIGN_IN_ENDPOINTS.some(path => req.url.startsWith(`${API_CONFIG.BASE_URL}${path}`));
      if (error.status === 401 && isApiRequest && !isAuthEndpoint) {
        return handle401Error(authService, authReq, next, router);
      }
      return throwError(() => error);
    })
  );
};

let isRefreshing = false;
const refreshTokenSubject = new BehaviorSubject<string | null>(null);

function handle401Error(authService: AuthService, request: HttpRequest<unknown>, next: HttpHandlerFn, router: Router): Observable<HttpEvent<unknown>> {
  // The token this request was sent with is already out of date: something else stored a newer one
  // meanwhile (a password change, or a refresh in another tab, since tabs share localStorage).
  // Retry with that instead of refreshing, which would fail with the now-replaced refresh token.
  const stored = authService.getInternalAccessToken();
  if (stored && request.headers.get('Authorization') !== `Bearer ${stored}`) {
    return next(request.clone({setHeaders: {Authorization: `Bearer ${stored}`}}));
  }

  if (!isRefreshing) {
    isRefreshing = true;
    refreshTokenSubject.next(null);
    const refreshTokenSent = authService.getInternalRefreshToken();

    return authService.internalRefreshToken().pipe(
      switchMap(response => {
        isRefreshing = false;
        const { accessToken, refreshToken } = response;
        if (accessToken && refreshToken) {
          authService.saveInternalTokens(accessToken, refreshToken);
          refreshTokenSubject.next(accessToken);
        }
        return next(request.clone({
          setHeaders: { Authorization: `Bearer ${accessToken}` }
        }));
      }),
      catchError(err => {
        isRefreshing = false;
        // Another tab refreshed first and stored a new pair: use it rather than signing out.
        const current = authService.getInternalAccessToken();
        if (current && authService.getInternalRefreshToken() !== refreshTokenSent) {
          refreshTokenSubject.next(current);
          return next(request.clone({setHeaders: {Authorization: `Bearer ${current}`}}));
        }
        forceLogout(authService, router);
        return throwError(() => err);
      })
    );
  }

  return refreshTokenSubject.pipe(
    filter(token => token !== null),
    take(1),
    switchMap(token =>
      next(request.clone({
        setHeaders: { Authorization: `Bearer ${token}` }
      }))
    )
  );
}

function forceLogout(authService: AuthService, router: Router): void {
  authService.logout();
}
