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
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';

import { afterLogin } from '../../../core/auth/auth.guards';
import { AuthService, GOOGLE_LOGIN_URL, activeRoles } from '../../../core/auth/auth.service';
import { errorMessage } from '../../../core/auth/problem-messages';
import { PasswordField } from '../../../shared/components/password-field/password-field';

const MESSAGES: Record<string, string> = {
  INVALID_CREDENTIALS: 'Email or password is incorrect.',
  ACCOUNT_SUSPENDED: 'This account is suspended. Contact SwiftDrop support.',
};

@Component({
  selector: 'app-login-page',
  imports: [ReactiveFormsModule, RouterLink, PasswordField],
  templateUrl: './login-page.html',
  styleUrl: './login-page.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class LoginPage {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  private readonly injector = inject(Injector);

  protected readonly googleLoginUrl = GOOGLE_LOGIN_URL;
  protected readonly submitting = signal(false);
  protected readonly submitted = signal(false);
  protected readonly serverError = signal<string | null>(null);
  private readonly errorAlert = viewChild<ElementRef<HTMLElement>>('errorAlert');

  protected readonly form = inject(NonNullableFormBuilder).group({
    email: ['', [Validators.required, Validators.email]],
    password: ['', Validators.required],
  });

  /** Show a field's error after the user has left it or tried to submit. */
  protected showError(name: 'email' | 'password'): boolean {
    const control = this.form.controls[name];
    return control.invalid && (control.touched || this.submitted());
  }

  protected submit(): void {
    this.submitted.set(true);
    this.serverError.set(null);
    if (this.form.invalid || this.submitting()) {
      this.form.markAllAsTouched();
      return;
    }
    this.submitting.set(true);
    const { email, password } = this.form.getRawValue();
    this.auth.login({ email: email.trim(), password }).subscribe({
      next: (user) => {
        // Back to the page that asked for login, otherwise to this user's own start page.
        // Someone holding several roles chooses which one to act as first.
        const returnUrl = this.route.snapshot.queryParamMap.get('returnUrl');
        const isMerchant = activeRoles(user).includes('MERCHANT');
        let target = afterLogin(user, returnUrl);
        if (isMerchant && (target === '/customer' || target.startsWith('/customer/'))) {
          target = '/merchant/dashboard';
        }
        void this.router.navigateByUrl(target);
      },
      error: (error: unknown) => {
        this.submitting.set(false);
        this.serverError.set(errorMessage(error, MESSAGES));
        // Move focus to the message so screen-reader and keyboard users notice it.
        afterNextRender(() => this.errorAlert()?.nativeElement.focus(), { injector: this.injector });
      },
    });
  }
}
