import {inject} from '@angular/core';
import {CanActivateFn, Router} from '@angular/router';
import {filter, map, take} from 'rxjs/operators';
import {User, UserService} from '../../../features/settings/user-management/user.service';

/**
 * A route guard that lets the user in if their permissions allow it, and sends them to the
 * dashboard if not. It waits until the user's details have loaded: deciding before then turned
 * everyone away from a page they opened directly, reloaded or opened in a new tab.
 */
export function permissionGuard(allowed: (permissions: User['permissions']) => boolean): CanActivateFn {
  return () => {
    const userService = inject(UserService);
    const router = inject(Router);
    return userService.userState$.pipe(
      filter(state => state.loaded),
      take(1),
      map(state => state.user && allowed(state.user.permissions) ? true : router.createUrlTree(['/dashboard']))
    );
  };
}
