import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter, UrlTree } from '@angular/router';

import { exampleUser } from '../../testing/auth-fixtures';
import { AuthUser } from './auth.models';
import { AuthService } from './auth.service';
import {
  accountTypeGuard,
  dispatcherGuard,
  roleChoiceGuard,
  HOME_AFTER_LOGIN,
  homeFor,
  roleGuard,
  safeReturnUrl,
} from './auth.guards';

describe('safeReturnUrl', () => {
  it('keeps paths inside the app', () => {
    expect(safeReturnUrl('/account')).toBe('/account');
    expect(safeReturnUrl('/merchant/orders?page=2')).toBe('/merchant/orders?page=2');
  });

  it('refuses anything that could leave the app', () => {
    for (const value of [
      'https://evil.example',
      '//evil.example',
      'evil.example',
      '',
      null,
      undefined,
    ]) {
      expect(safeReturnUrl(value)).toBe(HOME_AFTER_LOGIN);
    }
  });

  it('falls back to the given page', () => {
    expect(safeReturnUrl(null, '/dispatcher')).toBe('/dispatcher');
  });
});

describe('homeFor', () => {
  const as = (roles: AuthUser['roles'], extra: Partial<AuthUser> = {}): AuthUser => ({
    ...exampleUser,
    roles,
    ...extra,
  });

  it('sends each role to its own start page, most specialised first', () => {
    expect(homeFor(as(['CUSTOMER']))).toBe('/customer');
    expect(homeFor(as(['CUSTOMER', 'COURIER']))).toBe('/courier');
    expect(homeFor(as(['CUSTOMER', 'MERCHANT']))).toBe('/merchant/dashboard');
    expect(homeFor(as(['CUSTOMER', 'MERCHANT', 'COURIER']))).toBe('/merchant/dashboard');
    expect(homeFor(as(['DISPATCHER']))).toBe('/dispatcher');
  });

  it('sends a dispatcher with an initial password to the account page first', () => {
    expect(homeFor(as(['DISPATCHER'], { mustChangePassword: true }))).toBe('/account');
  });

  it('sends signed-out visitors to login', () => {
    expect(homeFor(null)).toBe('/login');
  });

  it('sends pending, rejected and suspended applicants to their application status page', () => {
    for (const status of ['PENDING', 'REJECTED', 'SUSPENDED'] as const) {
      expect(homeFor(as(['CUSTOMER'], { courierApplicationStatus: status }))).toBe('/courier/application');
      expect(homeFor(as(['CUSTOMER'], { merchantApplicationStatus: status }))).toBe('/merchant/application');
    }
  });

  it('sends approved couriers and merchants to their dashboards', () => {
    expect(homeFor(as(['CUSTOMER', 'COURIER'], { courierApplicationStatus: 'APPROVED' }))).toBe('/courier');
    expect(homeFor(as(['CUSTOMER', 'MERCHANT'], { merchantApplicationStatus: 'APPROVED' }))).toBe(
      '/merchant/dashboard',
    );
  });

  it('prefers a role the user already holds over another pending application', () => {
    expect(
      homeFor(as(['CUSTOMER', 'COURIER'], { courierApplicationStatus: 'APPROVED', merchantApplicationStatus: 'PENDING' })),
    ).toBe('/courier');
  });

  it('asks a new Google user to choose an account type first', () => {
    expect(homeFor(as(['CUSTOMER'], { accountTypeChosen: false }))).toBe('/onboarding/account-type');
    expect(homeFor(as(['CUSTOMER'], { accountTypeChosen: true }))).toBe('/customer');
  });

  it('starts a person with several roles at the role this session acts as', () => {
    expect(homeFor(as(['CUSTOMER', 'COURIER'], { activeRole: 'CUSTOMER' }))).toBe('/customer');
    expect(homeFor(as(['CUSTOMER', 'COURIER'], { activeRole: 'COURIER' }))).toBe('/courier');
    expect(homeFor(as(['CUSTOMER', 'MERCHANT'], { activeRole: 'MERCHANT' }))).toBe('/merchant/dashboard');
  });

  it('treats a user object without the onboarding field as having chosen (older backend)', () => {
    expect(homeFor(as(['CUSTOMER'], { accountTypeChosen: undefined }))).toBe('/customer');
  });
});

describe('roleGuard with role-limited sessions', () => {
  it('keeps a courier acting as a customer out of courier pages', () => {
    TestBed.resetTestingModule();
    const user = { ...exampleUser, roles: ['CUSTOMER', 'COURIER'] as AuthUser['roles'], activeRole: 'CUSTOMER' as const };
    TestBed.configureTestingModule({
      providers: [provideRouter([]), { provide: AuthService, useValue: { user: signal(user) } }],
    });
    const result = TestBed.runInInjectionContext(() =>
      roleGuard('COURIER')({} as never, { url: '/courier/deliveries' } as never),
    );
    expect(TestBed.inject(Router).serializeUrl(result as UrlTree)).toBe('/account?notice=forbidden');
  });
});

describe('roleChoiceGuard', () => {
  function run(user: Partial<AuthUser> | null) {
    TestBed.resetTestingModule();
    TestBed.configureTestingModule({
      providers: [
        provideRouter([]),
        { provide: AuthService, useValue: { user: signal(user ? { ...exampleUser, ...user } : null) } },
      ],
    });
    return TestBed.runInInjectionContext(() => roleChoiceGuard({} as never, { url: '/choose-role' } as never));
  }
  const path = (result: unknown) => TestBed.inject(Router).serializeUrl(result as UrlTree);

  it('lets in people who hold several roles', () => {
    expect(run({ roles: ['CUSTOMER', 'COURIER'], activeRole: 'COURIER' })).toBe(true);
  });

  it('sends people with one role, or none yet, to their start page', () => {
    expect(path(run({ roles: ['CUSTOMER'] }))).toBe('/customer');
    expect(path(run({ roles: ['DISPATCHER'], mustChangePassword: true }))).toBe('/account');
    expect(path(run(null))).toBe('/login');
  });
});

describe('accountTypeGuard', () => {
  function run(user: Partial<AuthUser> | null) {
    TestBed.resetTestingModule();
    TestBed.configureTestingModule({
      providers: [
        provideRouter([]),
        { provide: AuthService, useValue: { user: signal(user ? { ...exampleUser, ...user } : null) } },
      ],
    });
    return TestBed.runInInjectionContext(() => accountTypeGuard({} as never, { url: '/onboarding/account-type' } as never));
  }
  const path = (result: unknown) => TestBed.inject(Router).serializeUrl(result as UrlTree);

  it('lets in signed-in users who have not chosen yet', () => {
    expect(run({ roles: ['CUSTOMER'], accountTypeChosen: false })).toBe(true);
  });

  it('sends users who already chose to their own start page', () => {
    expect(path(run({ roles: ['CUSTOMER'], accountTypeChosen: true }))).toBe('/customer');
    expect(path(run({ roles: ['DISPATCHER'], accountTypeChosen: true }))).toBe('/dispatcher');
  });

  it('sends signed-out visitors to login', () => {
    expect(path(run(null))).toBe('/login');
  });
});

describe('roleGuard', () => {
  function run(user: Partial<AuthUser> | null, guard = roleGuard('MERCHANT')) {
    TestBed.resetTestingModule();
    TestBed.configureTestingModule({
      providers: [provideRouter([]), { provide: AuthService, useValue: { user: signal(user) } }],
    });
    const result = TestBed.runInInjectionContext(() =>
      guard({} as never, { url: '/merchant/api-keys' } as never),
    );
    return result instanceof UrlTree ? TestBed.inject(Router).serializeUrl(result) : result;
  }

  it('lets in users with one of the roles', () => {
    expect(run({ roles: ['CUSTOMER', 'MERCHANT'] })).toBe(true);
    expect(run({ roles: ['COURIER'] }, roleGuard('MERCHANT', 'COURIER'))).toBe(true);
  });

  it('sends signed-out visitors to login and back afterwards', () => {
    expect(run(null)).toBe('/login?returnUrl=%2Fmerchant%2Fapi-keys');
  });

  it('sends users without the role to their account with a notice', () => {
    expect(run({ roles: ['CUSTOMER'] })).toBe('/account?notice=forbidden');
  });

  it('ignores roles the token does not carry yet (initial password)', () => {
    expect(run({ roles: ['DISPATCHER'], mustChangePassword: true }, dispatcherGuard)).toBe(
      '/account?notice=forbidden',
    );
  });
});

describe('dispatcherGuard', () => {
  it('allows dispatchers and redirects other signed-in roles', () => {
    const user = signal({ roles: ['DISPATCHER'] });
    TestBed.configureTestingModule({
      providers: [provideRouter([]), { provide: AuthService, useValue: { user } }],
    });

    const allowed = TestBed.runInInjectionContext(() => dispatcherGuard({} as never, {} as never));
    expect(allowed).toBe(true);

    user.set({ roles: ['CUSTOMER'] });
    const denied = TestBed.runInInjectionContext(() => dispatcherGuard({} as never, {} as never));
    expect(denied).toBeInstanceOf(UrlTree);
    expect(TestBed.inject(Router).serializeUrl(denied as UrlTree)).toBe(
      '/account?notice=forbidden',
    );
  });
});
