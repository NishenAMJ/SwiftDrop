import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  Injector,
  afterNextRender,
  inject,
  signal,
  viewChild,
} from '@angular/core';
import { FormControl, FormGroup, ReactiveFormsModule } from '@angular/forms';
import { Router } from '@angular/router';

import { homeFor } from '../../../core/auth/auth.guards';
import { AccountType } from '../../../core/auth/auth.models';
import { AuthService } from '../../../core/auth/auth.service';
import { errorMessage } from '../../../core/auth/problem-messages';
import { AccountTypeChoice } from '../../../shared/components/account-type-choice/account-type-choice';

/** Applicants fill in the existing application form, which also records their choice. */
const APPLICATION_PAGE: Partial<Record<AccountType, string>> = {
  COURIER: '/courier/application',
  MERCHANT: '/merchant/application',
};

/**
 * A new Google user chooses Customer, Courier or Merchant (password signups choose on the signup
 * form). Only reachable until a choice is recorded; see accountTypeGuard. Choosing grants no
 * role: courier and merchant tools unlock after a dispatcher approves the application.
 */
@Component({
  selector: 'app-account-type-page',
  imports: [ReactiveFormsModule, AccountTypeChoice],
  templateUrl: './account-type-page.html',
  styleUrl: './account-type-page.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class AccountTypePage {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly injector = inject(Injector);

  protected readonly accountType = new FormControl<AccountType>('CUSTOMER', { nonNullable: true });
  protected readonly form = new FormGroup({ accountType: this.accountType });
  protected readonly saving = signal(false);
  protected readonly serverError = signal<string | null>(null);
  private readonly errorAlert = viewChild<ElementRef<HTMLElement>>('errorAlert');

  protected submit(): void {
    if (this.saving()) {
      return;
    }
    this.serverError.set(null);
    const application = APPLICATION_PAGE[this.accountType.value];
    if (application) {
      void this.router.navigateByUrl(application);
      return;
    }
    this.saving.set(true);
    this.auth.chooseCustomerAccount().subscribe({
      next: (user) => void this.router.navigateByUrl(homeFor(user), { replaceUrl: true }),
      error: (error: unknown) => {
        this.saving.set(false);
        this.serverError.set(errorMessage(error));
        afterNextRender(() => this.errorAlert()?.nativeElement.focus(), {
          injector: this.injector,
        });
      },
    });
  }
}
