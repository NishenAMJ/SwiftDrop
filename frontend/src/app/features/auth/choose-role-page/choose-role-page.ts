import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  Injector,
  afterNextRender,
  computed,
  inject,
  signal,
  viewChild,
} from '@angular/core';
import { FormControl, FormGroup, ReactiveFormsModule } from '@angular/forms';
import { ActivatedRoute, Router } from '@angular/router';

import { homeFor, safeReturnUrl } from '../../../core/auth/auth.guards';
import { AuthUser, ROLE_LABELS, Role } from '../../../core/auth/auth.models';
import { AuthService } from '../../../core/auth/auth.service';
import { errorMessage } from '../../../core/auth/problem-messages';
import {
  RadioCardGroup,
  RadioCardOption,
} from '../../../shared/components/radio-card-group/radio-card-group';

/** Most specialised first, the same order identity uses for a login's default role. */
const ROLE_ORDER: readonly Role[] = ['DISPATCHER', 'MERCHANT', 'COURIER', 'CUSTOMER'];

const ROLE_DESCRIPTIONS: Record<Role, string> = {
  DISPATCHER: 'Assign deliveries, review applications and run daily operations.',
  MERCHANT: 'Create orders, manage API keys and follow your business deliveries.',
  COURIER: 'See your assigned deliveries and update their progress.',
  CUSTOMER: 'Send parcels, track deliveries and see your bookings.',
};

/**
 * After login, a person holding several roles chooses which one to act as (role-limited
 * sessions: the access token then carries only that role). Also reachable from "Switch role" in
 * the menu. Only roles the account holds are offered; identity checks again on the server.
 */
@Component({
  selector: 'app-choose-role-page',
  imports: [ReactiveFormsModule, RadioCardGroup],
  templateUrl: './choose-role-page.html',
  styleUrl: './choose-role-page.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ChooseRolePage {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  private readonly injector = inject(Injector);

  protected readonly options = computed<RadioCardOption<Role>[]>(() =>
    ROLE_ORDER.filter((role) => this.auth.heldRoles().includes(role)).map((role) => ({
      value: role,
      label: ROLE_LABELS[role],
      description: ROLE_DESCRIPTIONS[role],
    })),
  );
  protected readonly role = new FormControl<Role>(
    this.auth.user()?.activeRole ?? this.options()[0]?.value,
    {
      nonNullable: true,
    },
  );
  protected readonly form = new FormGroup({ role: this.role });
  protected readonly saving = signal(false);
  protected readonly serverError = signal<string | null>(null);
  private readonly errorAlert = viewChild<ElementRef<HTMLElement>>('errorAlert');

  protected submit(): void {
    if (this.saving()) {
      return;
    }
    this.serverError.set(null);
    const chosen = this.role.value;
    if (chosen === this.auth.user()?.activeRole) {
      this.continueAs(this.auth.user());
      return;
    }
    this.saving.set(true);
    this.auth.switchRole(chosen).subscribe({
      next: (user) => this.continueAs(user),
      error: (error: unknown) => {
        this.saving.set(false);
        this.serverError.set(errorMessage(error));
        afterNextRender(() => this.errorAlert()?.nativeElement.focus(), {
          injector: this.injector,
        });
      },
    });
  }

  private continueAs(user: AuthUser | null): void {
    const returnUrl = this.route.snapshot.queryParamMap.get('returnUrl');
    void this.router.navigateByUrl(safeReturnUrl(returnUrl, homeFor(user)), { replaceUrl: true });
  }
}
