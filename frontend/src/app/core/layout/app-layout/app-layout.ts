import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  computed,
  inject,
  signal,
} from '@angular/core';
import { NavigationEnd, Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { filter } from 'rxjs';

import { homeFor } from '../../auth/auth.guards';
import { ROLE_LABELS, Role } from '../../auth/auth.models';
import { AuthService } from '../../auth/auth.service';

interface NavItem {
  label: string;
  path: string;
  exact?: boolean;
}

interface NavGroup {
  heading: string;
  items: NavItem[];
}

/** Most specialised first: the label shown next to the user's name. */
const ROLE_PRIORITY: readonly Role[] = ['DISPATCHER', 'MERCHANT', 'COURIER', 'CUSTOMER'];

/**
 * Frame for signed-in screens: header, role-aware navigation and the page. Shows only the links
 * for roles the user's token carries (frontend/style.md section 6); the backend still checks every
 * request. Below 1024px the sidebar becomes a menu opened from the header.
 */
@Component({
  selector: 'app-app-layout',
  imports: [RouterOutlet, RouterLink, RouterLinkActive],
  templateUrl: './app-layout.html',
  styleUrl: './app-layout.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class AppLayout {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  protected readonly user = this.auth.user;
  protected readonly menuOpen = signal(false);
  protected readonly currentUrl = signal(this.router.url);
  protected readonly signingOut = signal(false);

  protected readonly home = computed(() => homeFor(this.user()));

  protected readonly roleLabel = computed(() => {
    const roles = this.auth.roles();
    const main = ROLE_PRIORITY.find((role) => roles.includes(role));
    return main ? ROLE_LABELS[main] : 'Account';
  });

  protected readonly navGroups = computed<NavGroup[]>(() => {
    const has = (role: Role) => this.auth.roles().includes(role);
    const groups: NavGroup[] = [];

    if (has('DISPATCHER')) {
      groups.push(
        { heading: 'Dashboard', items: [{ label: 'Overview', path: '/dispatcher', exact: true }] },
        { heading: 'Warehouse operations', items: [
          { label: 'Warehouse overview', path: '/warehouse', exact: true },
          { label: 'Warehouses', path: '/warehouse/warehouses', exact: true },
          { label: 'Arrivals', path: '/warehouse/intake', exact: true },
          { label: 'Sorting', path: '/warehouse/sorting', exact: true },
          { label: 'Transfers', path: '/warehouse/transfers', exact: true },
        ] },
        { heading: 'Bookings & delivery', items: [
          { label: 'Courier assignments', path: '/dispatcher/assignments' },
          { label: 'Delivery issues', path: '/dispatcher/delivery-issues' },
          { label: 'Courier categories', path: '/dispatcher/courier-categories' },
          { label: 'Couriers', path: '/dispatcher/courier-fleet' },
        ] },
        { heading: 'People', items: [
          { label: 'Merchant applications', path: '/dispatcher/merchants' },
          { label: 'Courier applications', path: '/dispatcher/couriers', exact: true },
          { label: 'Users', path: '/dispatcher/users' },
        ] },
        { heading: 'Settings & reports', items: [
          { label: 'Delivery zones', path: '/dispatcher/delivery-zones' },
          { label: 'Pricing rules', path: '/dispatcher/pricing-rules' },
          { label: 'Payments and refunds', path: '/dispatcher/payments' },
          { label: 'Cash reconciliation', path: '/dispatcher/cash-reconciliation' },
          { label: 'Merchant finance', path: '/dispatcher/merchant-finance' },
          { label: 'Tracking reports', path: '/tracking/reports' },
          { label: 'Failed webhooks', path: '/webhooks/failed' },
        ] },
      );
    }
    if (has('MERCHANT')) {
      groups.push({
        heading: 'Merchant',
        items: [
          { label: 'API keys', path: '/merchant/api-keys' },
          { label: 'Merchant dashboard', path: '/merchant/dashboard' },
          { label: 'Create order', path: '/merchant/create-order' },
          { label: 'Orders', path: '/merchant/orders' },
          { label: 'Webhooks', path: '/webhooks' },
          { label: 'Payment history', path: '/merchant/payments' },
          { label: 'Ledger and settlements', path: '/merchant/finance' },
          { label: 'Merchant account', path: '/merchant/application' },
        ],
      });
    }
    if (has('COURIER')) {
      groups.push({
        heading: 'Courier',
        items: [
          { label: 'My deliveries', path: '/courier/deliveries' },
          { label: 'COD cash handovers', path: '/courier/cash-handovers' },
          { label: 'Courier account', path: '/courier/application' },
        ],
      });
    }
    if (has('CUSTOMER')) {
      // Roles the account holds, not just the one this session acts as: a merchant acting as a
      // customer is not invited to become a merchant again (they switch role instead).
      const holds = (role: Role) => this.auth.heldRoles().includes(role);
      const items: NavItem[] = [{ label: 'Customer portal', path: '/customer' }];
      if (!holds('MERCHANT')) {
        items.push({ label: 'Become a merchant', path: '/merchant/application' });
      }
      if (!holds('COURIER')) {
        items.push({ label: 'Become a courier', path: '/courier/application' });
      }
      groups.push({ heading: 'Customer', items });
    }
    const account: NavItem[] = [{ label: 'Your account', path: '/account' }];
    if (this.auth.heldRoles().length > 1) {
      account.push({ label: 'Switch role', path: '/choose-role' });
    }
    groups.push({ heading: 'Account', items: account });
    return groups;
  });

  constructor() {
    // Close the mobile menu once a link has been followed.
    const subscription = this.router.events
      .pipe(filter((event) => event instanceof NavigationEnd))
      .subscribe(() => {
        this.menuOpen.set(false);
        this.currentUrl.set(this.router.url);
      });
    inject(DestroyRef).onDestroy(() => subscription.unsubscribe());
  }

  protected isGroupActive(group: NavGroup): boolean {
    const url = this.currentUrl().split(/[?#]/, 1)[0];
    return group.items.some((item) =>
      item.exact ? url === item.path : url === item.path || url.startsWith(item.path + '/'),
    );
  }

  protected toggleMenu(): void {
    this.menuOpen.update((open) => !open);
  }

  protected closeMenu(): void {
    this.menuOpen.set(false);
  }

  /** With <base href="/">, a plain "#id" link would leave the page; move focus instead. */
  protected skipToMain(event: Event, main: HTMLElement): void {
    event.preventDefault();
    main.focus();
  }

  protected logout(): void {
    if (this.signingOut()) {
      return;
    }
    this.signingOut.set(true);
    // Logged out locally either way; the cookie expires on its own.
    const done = () => void this.router.navigateByUrl('/login');
    this.auth.logout().subscribe({ complete: done, error: done });
  }
}
