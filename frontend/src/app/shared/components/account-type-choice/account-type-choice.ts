import { ChangeDetectionStrategy, Component, input } from '@angular/core';
import { FormControl } from '@angular/forms';

import { AccountType } from '../../../core/auth/auth.models';
import { RadioCardGroup, RadioCardOption } from '../radio-card-group/radio-card-group';

/** The account types anyone may choose. Dispatchers are created internally, never chosen. */
export const ACCOUNT_TYPES: readonly RadioCardOption<AccountType>[] = [
  {
    value: 'CUSTOMER',
    label: 'Customer',
    description: 'Send parcels and track deliveries. You can start right away.',
  },
  {
    value: 'COURIER',
    label: 'Courier',
    description: 'Deliver parcels for SwiftDrop. A dispatcher reviews your application first.',
  },
  {
    value: 'MERCHANT',
    label: 'Merchant',
    description: 'Send orders from your business. A dispatcher reviews your application first.',
  },
];

/**
 * Radio group for choosing Customer, Courier or Merchant (signup and Google onboarding). The
 * choice only decides where the person goes next: courier and merchant roles still need a
 * dispatcher's approval on the server.
 */
@Component({
  selector: 'app-account-type-choice',
  imports: [RadioCardGroup],
  template: `<app-radio-card-group
    [control]="control()"
    [idPrefix]="idPrefix() + '-accountType'"
    legend="Account type"
    [options]="types"
  />`,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class AccountTypeChoice {
  readonly control = input.required<FormControl<AccountType>>();
  /** Makes the radio ids unique on the page, e.g. `register` gives `register-accountType-COURIER`. */
  readonly idPrefix = input.required<string>();

  protected readonly types = ACCOUNT_TYPES;
}
