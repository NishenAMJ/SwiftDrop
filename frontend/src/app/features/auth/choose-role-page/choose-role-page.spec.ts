import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { ActivatedRoute, Router, convertToParamMap, provideRouter } from '@angular/router';

import { exampleUser, problem, tokenResponse } from '../../../testing/auth-fixtures';
import { AuthUser, Role } from '../../../core/auth/auth.models';
import { AuthService } from '../../../core/auth/auth.service';
import { ChooseRolePage } from './choose-role-page';

describe('ChooseRolePage', () => {
  let fixture: ComponentFixture<ChooseRolePage>;
  let http: HttpTestingController;
  let page: HTMLElement;
  let navigate: ReturnType<typeof vi.spyOn>;

  const holder: AuthUser = { ...exampleUser, roles: ['CUSTOMER', 'COURIER', 'MERCHANT'] };

  async function open(activeRole: Role, query: Record<string, string> = {}) {
    TestBed.configureTestingModule({
      imports: [ChooseRolePage],
      providers: [
        provideRouter([]),
        provideHttpClient(),
        provideHttpClientTesting(),
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { queryParamMap: convertToParamMap(query) } },
        },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    TestBed.inject(AuthService).login({ email: holder.email, password: 'x' }).subscribe();
    http.expectOne('/api/v1/auth/login').flush(tokenResponse(holder, 'access-1', activeRole));
    navigate = vi.spyOn(TestBed.inject(Router), 'navigateByUrl').mockResolvedValue(true);
    fixture = TestBed.createComponent(ChooseRolePage);
    page = fixture.nativeElement;
    await fixture.whenStable();
  }

  afterEach(() => http.verify());

  async function choose(role: Role) {
    page.querySelector<HTMLInputElement>(`#choose-role-${role}`)!.click();
    page.querySelector('form')!.dispatchEvent(new Event('submit'));
    await fixture.whenStable();
  }

  it('lists only the roles the account holds, most specialised first, with the current one selected', async () => {
    await open('MERCHANT');
    const radios = Array.from(page.querySelectorAll<HTMLInputElement>('input[type="radio"]'));
    expect(radios.map((r) => r.value)).toEqual(['MERCHANT', 'COURIER', 'CUSTOMER']);
    expect(radios.find((r) => r.checked)?.value).toBe('MERCHANT');
    expect(page.querySelector('fieldset legend')?.textContent).toContain('Continue as');
    expect(page.textContent).not.toContain('Dispatcher');
  });

  it('continues with the current role without calling the server', async () => {
    await open('MERCHANT');
    await choose('MERCHANT');
    http.expectNone('/api/v1/auth/switch-role');
    expect(navigate).toHaveBeenCalledWith('/merchant/dashboard', { replaceUrl: true });
  });

  it('switches to another role and goes to its start page', async () => {
    await open('MERCHANT');
    await choose('COURIER');
    const request = http.expectOne('/api/v1/auth/switch-role');
    expect(request.request.body).toEqual({ role: 'COURIER' });
    request.flush(tokenResponse(holder, 'access-2', 'COURIER'));
    await fixture.whenStable();
    expect(navigate).toHaveBeenCalledWith('/courier', { replaceUrl: true });
  });

  it('returns to the page that asked for login, if it is inside the app', async () => {
    await open('CUSTOMER', { returnUrl: '/customer/bookings' });
    await choose('CUSTOMER');
    expect(navigate).toHaveBeenCalledWith('/customer/bookings', { replaceUrl: true });
  });

  it('ignores a return address outside the app', async () => {
    await open('CUSTOMER', { returnUrl: 'https://evil.example' });
    await choose('CUSTOMER');
    expect(navigate).toHaveBeenCalledWith('/customer', { replaceUrl: true });
  });

  it('explains a refused switch and stays', async () => {
    await open('MERCHANT');
    await choose('COURIER');
    http
      .expectOne('/api/v1/auth/switch-role')
      .flush(problem('ROLE_NOT_HELD', { status: 403 }), { status: 403, statusText: 'Forbidden' });
    await fixture.whenStable();
    expect(page.querySelector('[role="alert"]')?.textContent?.trim().length).toBeGreaterThan(0);
    expect(navigate).not.toHaveBeenCalled();
  });
});
