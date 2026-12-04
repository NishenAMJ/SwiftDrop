import { inject } from '@angular/core';
import { CanActivateFn, RedirectFunction, Router } from '@angular/router';

import { ApplicationStatus } from '../../shared/models/application';
import { AuthUser, Role } from './auth.models';
import { AuthService, activeRoles, heldRoles } from './auth.service';

/** Fallback when no better page is known, for example after a refused return URL. */
export const HOME_AFTER_LOGIN = '/account';

/** Where a new Google user chooses Customer, Merchant or Courier. */
export const ACCOUNT_TYPE_PAGE = '/onboarding/account-type';

/**
 * Where each kind of user starts after logging in. Someone with several roles goes to the most
 * specialised one; the navigation shows the others. Then, for users without a specialised role:
 * a new Google user who hasn't chosen an account type is asked first, and someone whose merchant
 * or courier application isn't approved goes to its status page. A user who must change an
 * initial password goes to their account page first, because until then their token carries no
 * roles. Approval itself is enforced by the backend: the role is only granted once approved.
 */
export function homeFor(user: AuthUser | null | undefined): string {
  if (!user) {
    return '/login';
  }
  const roles = activeRoles(user);
  if (roles.includes('DISPATCHER')) {
    return '/dispatcher';
  }
  if (roles.includes('MERCHANT')) {
    return '/merchant/dashboard';
  }
  if (roles.includes('COURIER')) {
    return '/courier';
  }
  if (!roles.includes('CUSTOMER')) {
    return HOME_AFTER_LOGIN;
  }
  // Only an explicit false means "not chosen", so an older backend without the field still works.
  if (user.accountTypeChosen === false) {
    return ACCOUNT_TYPE_PAGE;
  }
  if (awaitingApproval(user.merchantApplicationStatus)) {
    return '/merchant/application';
  }
  if (awaitingApproval(user.courierApplicationStatus)) {
    return '/courier/application';
  }
  return '/customer';
}

/** Applied but not (or no longer) approved: pending, rejected or suspended. */
function awaitingApproval(status: ApplicationStatus | undefined): boolean {
  return status !== undefined && status !== 'APPROVED';
}

/** Where a person holding several roles chooses which one to act as. */
export const ROLE_CHOICE_PAGE = '/choose-role';

/**
 * Where to go right after logging in (password or Google). Someone holding several roles first
 * chooses which one to act as; the return address travels along. Others go to the return address
 * or their start page.
 */
export function afterLogin(user: AuthUser | null | undefined, returnUrl?: string | null): string {
  if (heldRoles(user).length > 1) {
    return returnUrl
      ? `${ROLE_CHOICE_PAGE}?returnUrl=${encodeURIComponent(returnUrl)}`
      : ROLE_CHOICE_PAGE;
  }
  return safeReturnUrl(returnUrl, homeFor(user));
}

/** For `redirectTo` on the root path: each user's own start page. */
export const redirectHome: RedirectFunction = () => homeFor(inject(AuthService).user());

/** Pages for signed-in users. Others go to login and come back afterwards. */
export const authGuard: CanActivateFn = (_route, state) => {
  if (inject(AuthService).isSignedIn()) {
    return true;
  }
  return inject(Router).createUrlTree(['/login'], { queryParams: { returnUrl: state.url } });
};

/** Login and register: a signed-in user goes straight to their own start page. */
export const guestGuard: CanActivateFn = () => {
  const auth = inject(AuthService);
  return auth.isSignedIn() ? inject(Router).parseUrl(homeFor(auth.user())) : true;
};

/**
 * Pages for users holding at least one of the given roles. Signed-out users go to login; signed-in
 * users without the role go to their account page with a notice. This only decides what the app
 * shows: the backend checks the role again on every request.
 */
export function roleGuard(...allowed: Role[]): CanActivateFn {
  return (_route, state) => {
    const auth = inject(AuthService);
    const router = inject(Router);
    const user = auth.user();
    if (!user) {
      return router.createUrlTree(['/login'], { queryParams: { returnUrl: state?.url } });
    }
    if (activeRoles(user).some((role) => allowed.includes(role))) {
      return true;
    }
    return router.createUrlTree([HOME_AFTER_LOGIN], { queryParams: { notice: 'forbidden' } });
  };
}

/** The account-type page: only for signed-in users who haven't chosen yet; others go home. */
export const accountTypeGuard: CanActivateFn = () => {
  const user = inject(AuthService).user();
  if (user?.accountTypeChosen === false) {
    return true;
  }
  return inject(Router).parseUrl(homeFor(user));
};

/** The role chooser: only for signed-in people holding several roles; others go home. */
export const roleChoiceGuard: CanActivateFn = () => {
  const user = inject(AuthService).user();
  if (heldRoles(user).length > 1) {
    return true;
  }
  return inject(Router).parseUrl(homeFor(user));
};

/** Dispatcher-only screens. Backend authorization remains the final authority. */
export const dispatcherGuard: CanActivateFn = roleGuard('DISPATCHER');

/** Only same-app paths, so a crafted link can't send people to another site after login. */
export function safeReturnUrl(
  value: string | null | undefined,
  fallback: string = HOME_AFTER_LOGIN,
): string {
  return value && value.startsWith('/') && !value.startsWith('//') ? value : fallback;
}
