import { ChangeDetectionStrategy, Component, input } from '@angular/core';
import { FormControl, ReactiveFormsModule } from '@angular/forms';

/** One option of a {@link RadioCardGroup}. */
export interface RadioCardOption<T extends string> {
  value: T;
  label: string;
  description: string;
}

/**
 * A labelled radio group shown as cards, each with a short description (account type at signup,
 * role choice after login). Radio ids are `{idPrefix}-{value}`; descriptions are linked with
 * aria-describedby. The selected card is marked by its radio and border, not by colour alone.
 */
@Component({
  selector: 'app-radio-card-group',
  imports: [ReactiveFormsModule],
  templateUrl: './radio-card-group.html',
  styleUrl: './radio-card-group.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class RadioCardGroup<T extends string> {
  readonly control = input.required<FormControl<T>>();
  readonly idPrefix = input.required<string>();
  readonly legend = input.required<string>();
  readonly options = input.required<readonly RadioCardOption<T>[]>();
}
