import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { firstValueFrom } from 'rxjs';

import { exampleUser, tokenResponse } from '../../testing/auth-fixtures';
import { AuthUser } from './auth.models';
import { AuthService } from './auth.service';

describe('AuthService', () => {
  let auth: AuthService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    auth = TestBed.inject(AuthService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('keeps the access token and user after login', async () => {
    const result = firstValueFrom(auth.login({ email: 'nimal@example.com', password: 'Secret-pass-1' }));
    const request = http.expectOne('/api/v1/auth/login');
    expect(request.request.method).toBe('POST');
    expect(request.request.body).toEqual({ email: 'nimal@example.com', password: 'Secret-pass-1' });
    request.flush(tokenResponse());

    expect(await result).toEqual(exampleUser);
    expect(auth.token()).toBe('access-1');
    expect(auth.isSignedIn()).toBe(true);
  });

  it('records the choice to stay a customer and keeps the session', async () => {
    auth.refresh().subscribe();
    http.expectOne('/api/v1/auth/refresh').flush(tokenResponse({ ...exampleUser, accountTypeChosen: false }, 'access-1', 'CUSTOMER'));

    const result = firstValueFrom(auth.chooseCustomerAccount());
    const request = http.expectOne('/api/v1/users/me/account-type');
    expect(request.request.method).toBe('POST');
    expect(request.request.body).toEqual({ accountType: 'CUSTOMER' });
    request.flush({ ...exampleUser, accountTypeChosen: true });

    expect((await result).accountTypeChosen).toBe(true);
    expect(auth.user()?.accountTypeChosen).toBe(true);
    expect(auth.roles()).toEqual(['CUSTOMER']);
    expect(auth.token()).toBe('access-1');
  });

  it('limits the session to the active role while remembering every role held', async () => {
    const multi = { ...exampleUser, roles: ['CUSTOMER', 'COURIER'] as AuthUser['roles'] };
    auth.login({ email: 'a@example.com', password: 'Secret-pass-1' }).subscribe();
    http.expectOne('/api/v1/auth/login').flush(tokenResponse(multi, 'access-1', 'COURIER'));

    expect(auth.roles()).toEqual(['COURIER']);
    expect(auth.heldRoles()).toEqual(['CUSTOMER', 'COURIER']);
    expect(auth.hasRole('CUSTOMER')).toBe(false);
  });

  it('switches role with the access token and the cookie, then acts as the new role', async () => {
    const multi = { ...exampleUser, roles: ['CUSTOMER', 'COURIER'] as AuthUser['roles'] };
    auth.login({ email: 'a@example.com', password: 'Secret-pass-1' }).subscribe();
    http.expectOne('/api/v1/auth/login').flush(tokenResponse(multi, 'access-1', 'COURIER'));

    const result = firstValueFrom(auth.switchRole('CUSTOMER'));
    const request = http.expectOne('/api/v1/auth/switch-role');
    expect(request.request.method).toBe('POST');
    expect(request.request.headers.get('Authorization')).toBe('Bearer access-1');
    expect(request.request.body).toEqual({ role: 'CUSTOMER' });
    request.flush(tokenResponse(multi, 'access-2', 'CUSTOMER'));

    expect((await result).activeRole).toBe('CUSTOMER');
    expect(auth.token()).toBe('access-2');
    expect(auth.roles()).toEqual(['CUSTOMER']);
  });

  it('refreshes an expired access token once and retries the switch', async () => {
    const multi = { ...exampleUser, roles: ['CUSTOMER', 'COURIER'] as AuthUser['roles'] };
    auth.login({ email: 'a@example.com', password: 'Secret-pass-1' }).subscribe();
    http.expectOne('/api/v1/auth/login').flush(tokenResponse(multi, 'access-1', 'COURIER'));

    const result = firstValueFrom(auth.switchRole('CUSTOMER'));
    http.expectOne('/api/v1/auth/switch-role').flush({ code: 'UNAUTHENTICATED' }, { status: 401, statusText: 'Unauthorized' });
    http.expectOne('/api/v1/auth/refresh').flush(tokenResponse(multi, 'access-2', 'COURIER'));
    const retry = http.expectOne('/api/v1/auth/switch-role');
    expect(retry.request.headers.get('Authorization')).toBe('Bearer access-2');
    retry.flush(tokenResponse(multi, 'access-3', 'CUSTOMER'));

    expect((await result).activeRole).toBe('CUSTOMER');
    expect(auth.token()).toBe('access-3');
  });

  it('shares one refresh request between callers', async () => {
    const first = firstValueFrom(auth.refresh());
    const second = firstValueFrom(auth.refresh());
    http.expectOne('/api/v1/auth/refresh').flush(tokenResponse(exampleUser, 'access-2'));

    expect(await first).toEqual(exampleUser);
    expect(await second).toEqual(exampleUser);
    expect(auth.token()).toBe('access-2');
  });

  it('restores nothing, quietly, when there is no valid refresh cookie', async () => {
    const restored = auth.restoreSession();
    http.expectOne('/api/v1/auth/refresh').flush({ code: 'REFRESH_TOKEN_INVALID' }, { status: 401, statusText: 'Unauthorized' });
    await restored;

    expect(auth.isSignedIn()).toBe(false);
    expect(auth.token()).toBeNull();
  });

  it('forgets the session on logout', async () => {
    auth.register({ email: 'a@example.com', password: 'Secret-pass-1', fullName: 'A' }).subscribe();
    http.expectOne('/api/v1/auth/register').flush(tokenResponse());

    const done = firstValueFrom(auth.logout(), { defaultValue: undefined });
    http.expectOne('/api/v1/auth/logout').flush(null, { status: 204, statusText: 'No Content' });
    await done;

    expect(auth.isSignedIn()).toBe(false);
    expect(auth.token()).toBeNull();
  });
});
