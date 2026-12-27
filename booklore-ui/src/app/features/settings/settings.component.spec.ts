import {DeferBlockBehavior, TestBed} from '@angular/core/testing';
import {provideRouter, Router} from '@angular/router';
import {TranslocoService} from '@jsverse/transloco';
import {of} from 'rxjs';
import {describe, expect, it, vi} from 'vitest';
import settings from '../../../i18n/en/settings.json';
import {UserService} from './user-management/user.service';
import {SettingsComponent} from './settings.component';

describe('Settings index', () => {
  async function render(admin: boolean) {
    await TestBed.configureTestingModule({
      deferBlockBehavior: DeferBlockBehavior.Manual,
      imports: [SettingsComponent],
      providers: [
        provideRouter([]),
        {provide: TranslocoService, useValue: {selectTranslateObject: () => of(settings)}},
        {provide: UserService, useValue: {userState$: of({user: {permissions: {admin}}})}}
      ]
    }).compileComponents();
    const navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);
    const fixture = TestBed.createComponent(SettingsComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    const root: HTMLElement = fixture.nativeElement;
    const search = root.querySelector('input[type=search]')!;
    const filter = (value: string) => {
      Object.assign(search, {value});
      search.dispatchEvent(new Event('input'));
      fixture.detectChanges();
    };
    return {root, search, filter, navigate};
  }

  it('can open the first matching setting by keyword', async () => {
    const {root, search, filter, navigate} = await render(true);
    expect(root.querySelectorAll('nav a')).toHaveLength(13);
    filter('  Kobo ');
    expect(root.querySelectorAll('nav a')).toHaveLength(1);
    expect(root.querySelector('nav a')?.textContent?.trim()).toBe('Devices');
    search.dispatchEvent(new KeyboardEvent('keydown', {key: 'Enter'}));
    expect(navigate).toHaveBeenLastCalledWith([], expect.objectContaining({queryParams: {tab: 'device'}}));
  });

  it('keeps restricted pages out of navigation and search', async () => {
    const {root, filter} = await render(false);
    expect(root.querySelector('nav [aria-current]')?.textContent?.trim()).toBe('Reader');
    filter('permissions');
    expect(root.querySelectorAll('nav a')).toHaveLength(0);
    expect(root.querySelector('[role=status]')?.textContent).toBe('No matching settings');
  });
});
