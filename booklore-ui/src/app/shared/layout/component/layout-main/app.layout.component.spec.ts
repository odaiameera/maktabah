import {Component, input, output, Pipe, PipeTransform} from '@angular/core';
import {ComponentFixture, TestBed} from '@angular/core/testing';
import {provideRouter, Router} from '@angular/router';
import {TranslocoPipe} from '@jsverse/transloco';
import {beforeEach, describe, expect, it, vi} from 'vitest';
import {MenuService} from '../layout-menu/service/app.menu.service';
import {AppSidebarComponent} from '../layout-sidebar/app.sidebar.component';
import {AppTopBarComponent} from '../layout-topbar/app.topbar.component';
import {AppLayoutComponent} from './app.layout.component';

@Component({
  selector: 'app-topbar',
  template: `<button #toggle class="layout-menu-button" [attr.aria-expanded]="navigationOpen()"
                     (click)="navigationRequested.emit(toggle)">Menu</button>`
})
class TopbarStub {
  readonly navigationOpen = input(false);
  readonly navigationRequested = output<HTMLButtonElement>();
}

@Component({selector: 'app-sidebar', template: ''})
class SidebarStub {}

@Pipe({name: 'transloco'})
class TranslocoStub implements PipeTransform {
  transform(key: string) { return key; }
}

describe('AppLayoutComponent navigation drawer', () => {
  let fixture: ComponentFixture<AppLayoutComponent>;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideRouter([{path: 'books', children: []}])]
    }).overrideComponent(AppLayoutComponent, {
      remove: {imports: [AppTopBarComponent, AppSidebarComponent, TranslocoPipe]},
      add: {imports: [TopbarStub, SidebarStub, TranslocoStub]}
    });
    fixture = TestBed.createComponent(AppLayoutComponent);
    fixture.detectChanges();
  });

  function element(selector: string): HTMLElement {
    return fixture.nativeElement.querySelector(selector);
  }

  function click(selector: string) {
    element(selector).click();
    fixture.detectChanges();
  }

  function expectDrawer(open: boolean) {
    expect(element('.layout-wrapper').classList.contains('drawer-open')).toBe(open);
    expect(element('.layout-menu-button').getAttribute('aria-expanded')).toBe(String(open));
    expect(element('.layout-sidebar').hasAttribute('inert')).toBe(!open);
    expect(element('.layout-main-container').hasAttribute('inert')).toBe(open);
    expect(element('app-topbar').hasAttribute('inert')).toBe(open);
  }

  it.each(['.layout-mask', '.drawer-close'])('opens from the menu button and closes via %s', selector => {
    expectDrawer(false);
    click('.layout-menu-button');
    expectDrawer(true);
    click(selector);
    expectDrawer(false);
  });

  it.each(['p-menu sidebar-popup', 'p-popover sidebar-popup', 'p-dialog'])('leaves Escape to a nested %s before closing', className => {
    click('.layout-menu-button');
    const overlay = document.createElement('div');
    overlay.className = className;
    document.body.appendChild(overlay);
    try {
      overlay.dispatchEvent(new KeyboardEvent('keydown', {key: 'Escape', bubbles: true}));
      fixture.detectChanges();
      expectDrawer(true);
    } finally {
      overlay.remove();
    }
    document.dispatchEvent(new KeyboardEvent('keydown', {key: 'Escape'}));
    fixture.detectChanges();
    expectDrawer(false);
  });

  it('closes on navigation and when choosing the current route again', async () => {
    const router = TestBed.inject(Router);
    for (const url of ['/books', '/books']) {
      click('.layout-menu-button');
      expectDrawer(true);
      await router.navigateByUrl(url);
      fixture.detectChanges();
      expectDrawer(false);
    }
  });

  it.each([
    {reopen: false, outcome: 'navigates after the drawer finishes closing'},
    {reopen: true, outcome: 'cancels the queued route if the drawer reopens'}
  ])('$outcome', async ({reopen}) => {
    const router = TestBed.inject(Router);
    const navigate = vi.spyOn(router, 'navigateByUrl').mockResolvedValue(true);
    const request = {url: router.parseUrl('/books?series=1'), extras: {replaceUrl: true}};
    let finish!: () => void;
    const finished = new Promise<void>(resolve => { finish = resolve; });
    const getAnimations = vi.fn(() => [{finished}]);
    Object.defineProperty(element('#navigation-drawer'), 'getAnimations', {value: getAnimations});

    click('.layout-menu-button');
    TestBed.inject(MenuService).navigationRequested.next(request);
    fixture.detectChanges();
    await fixture.whenStable();
    expectDrawer(false);
    expect(getAnimations).toHaveBeenCalled();
    expect(navigate).not.toHaveBeenCalled();

    if (reopen) click('.layout-menu-button');
    finish();
    await Promise.allSettled([finished]);
    if (reopen) {
      expect(navigate).not.toHaveBeenCalled();
      expectDrawer(true);
    } else {
      expect(navigate).toHaveBeenCalledExactlyOnceWith(request.url, request.extras);
    }
  });
});
