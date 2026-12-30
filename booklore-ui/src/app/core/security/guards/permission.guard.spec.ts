import {beforeEach, describe, expect, it} from 'vitest';
import {TestBed} from '@angular/core/testing';
import {provideRouter, Router, UrlTree} from '@angular/router';
import {BehaviorSubject, isObservable, Observable} from 'rxjs';
import {User, UserService, UserState} from '../../../features/settings/user-management/user.service';
import {MetadataManagerGuard} from './metadata-manager.guard';

const user = (permissions: Partial<User['permissions']>) => ({id: 1, permissions: {admin: false, ...permissions}} as User);

describe('permissionGuard', () => {
  let state: BehaviorSubject<UserState>;

  beforeEach(() => {
    state = new BehaviorSubject<UserState>({user: null, loaded: false, error: null});
    TestBed.configureTestingModule({
      providers: [provideRouter([]), {provide: UserService, useValue: {userState$: state.asObservable()}}]
    });
  });

  function run(): { result: () => boolean | UrlTree | undefined } {
    const outcome = TestBed.runInInjectionContext(() => MetadataManagerGuard({} as never, {} as never));
    if (!isObservable(outcome)) throw new Error('expected an observable');
    let result: boolean | UrlTree | undefined;
    (outcome as Observable<boolean | UrlTree>).subscribe(value => result = value);
    return {result: () => result};
  }

  const dashboard = () => TestBed.inject(Router).serializeUrl(TestBed.inject(Router).createUrlTree(['/dashboard']));

  it('waits for the user to load before deciding', () => {
    const guard = run();
    expect(guard.result()).toBeUndefined();

    state.next({user: user({canBulkEditMetadata: true}), loaded: true, error: null});
    expect(guard.result()).toBe(true);
  });

  it('lets admins in', () => {
    state.next({user: user({admin: true}), loaded: true, error: null});
    expect(run().result()).toBe(true);
  });

  it('sends a user without the permission to the dashboard', () => {
    state.next({user: user({canEditMetadata: true, canManageLibrary: true}), loaded: true, error: null});
    const result = run().result();
    expect(result).toBeInstanceOf(UrlTree);
    expect(TestBed.inject(Router).serializeUrl(result as UrlTree)).toBe(dashboard());
  });

  it('sends everyone to the dashboard if the user could not be loaded', () => {
    state.next({user: null, loaded: true, error: 'failed'});
    expect(run().result()).toBeInstanceOf(UrlTree);
  });
});
