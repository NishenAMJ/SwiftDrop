import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';

import { exampleUser, problem } from '../../../testing/auth-fixtures';
import { AccountTypePage } from './account-type-page';

describe('AccountTypePage', () => {
  let fixture: ComponentFixture<AccountTypePage>;
  let http: HttpTestingController;
  let page: HTMLElement;
  let navigate: ReturnType<typeof vi.spyOn>;

  beforeEach(async () => {
    TestBed.configureTestingModule({
      imports: [AccountTypePage],
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    });
    http = TestBed.inject(HttpTestingController);
    navigate = vi.spyOn(TestBed.inject(Router), 'navigateByUrl').mockResolvedValue(true);
    fixture = TestBed.createComponent(AccountTypePage);
    page = fixture.nativeElement;
    await fixture.whenStable();
  });

  afterEach(() => http.verify());

  async function choose(type: string) {
    page.querySelector<HTMLInputElement>(`#onboarding-accountType-${type}`)!.click();
    page.querySelector('form')!.dispatchEvent(new Event('submit'));
    await fixture.whenStable();
  }

  it('offers Customer, Courier and Merchant with Customer selected', () => {
    const radios = Array.from(page.querySelectorAll<HTMLInputElement>('input[type="radio"]'));
    expect(radios.map((r) => r.value)).toEqual(['CUSTOMER', 'COURIER', 'MERCHANT']);
    expect(radios.find((r) => r.checked)?.value).toBe('CUSTOMER');
    expect(page.querySelector('h1')?.textContent).toContain('How will you use SwiftDrop');
  });

  it('records the customer choice and goes to the customer portal', async () => {
    await choose('CUSTOMER');
    const request = http.expectOne('/api/v1/users/me/account-type');
    expect(request.request.body).toEqual({ accountType: 'CUSTOMER' });
    request.flush({ ...exampleUser, accountTypeChosen: true });
    expect(navigate).toHaveBeenCalledWith('/customer', { replaceUrl: true });
  });

  for (const [type, target] of [
    ['COURIER', '/courier/application'],
    ['MERCHANT', '/merchant/application'],
  ] as const) {
    it(`sends a ${type.toLowerCase()} to the application form without calling the server`, async () => {
      await choose(type);
      http.expectNone('/api/v1/users/me/account-type');
      expect(navigate).toHaveBeenCalledWith(target);
    });
  }

  it('shows a friendly message and stays when saving fails', async () => {
    await choose('CUSTOMER');
    http
      .expectOne('/api/v1/users/me/account-type')
      .flush(problem('INTERNAL_ERROR', { status: 500 }), {
        status: 500,
        statusText: 'Server Error',
      });
    await fixture.whenStable();

    expect(page.querySelector('[role="alert"]')?.textContent?.trim().length).toBeGreaterThan(0);
    expect(page.querySelector('[role="alert"]')?.textContent).not.toContain('INTERNAL_ERROR');
    expect(navigate).not.toHaveBeenCalled();
    expect(page.querySelector<HTMLButtonElement>('button[type="submit"]')!.disabled).toBe(false);
  });
});
