import {TestBed} from '@angular/core/testing';
import {TranslocoTestingModule} from '@jsverse/transloco';
import {MessageService} from 'primeng/api';
import {of} from 'rxjs';
import {expect, it, vi} from 'vitest';
import settingsReader from '../../../../../i18n/en/settings-reader.json';
import {UserService} from '../../user-management/user.service';
import {SettingsApplicationModeComponent} from './settings-application-mode.component';

it('shows each reader scope and immediately saves only the changed format', async () => {
  const user = {id: 42, userSettings: {perBookSetting: {pdf: 'Global'}}};
  const updateUserSetting = vi.fn();
  TestBed.configureTestingModule({
    imports: [TranslocoTestingModule.forRoot({langs: {en: {settingsReader}}})],
    providers: [
      {provide: UserService, useValue: {userState$: of({loaded: true, user}), updateUserSetting}},
      MessageService
    ]
  });
  const fixture = TestBed.createComponent(SettingsApplicationModeComponent);
  fixture.componentRef.setInput('userSettings', user.userSettings);
  fixture.detectChanges();
  await fixture.whenStable();
  fixture.detectChanges();

  const root: HTMLElement = fixture.nativeElement;
  expect(root.querySelectorAll('button[aria-pressed="true"]')).toHaveLength(4);
  const group = root.querySelector('[aria-labelledby="scope-epub"]')!;
  const [defaults, individual] = group.querySelectorAll('button');
  expect(individual.getAttribute('aria-pressed')).toBe('true');
  defaults.click();
  fixture.detectChanges();
  expect(defaults.getAttribute('aria-pressed')).toBe('true');
  expect(individual.getAttribute('aria-pressed')).toBe('false');
  defaults.click();
  expect(updateUserSetting).toHaveBeenCalledExactlyOnceWith(42, 'perBookSetting', {pdf: 'Global', epub: 'Global'});
});
