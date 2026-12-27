import {CdkTrapFocus} from '@angular/cdk/a11y';
import {afterNextRender, ChangeDetectorRef, Component, DestroyRef, DOCUMENT, ElementRef, inject, Injector, NgZone, signal, viewChild} from '@angular/core';
import {takeUntilDestroyed} from '@angular/core/rxjs-interop';
import {NavigationEnd, NavigationSkipped, Router, RouterOutlet} from '@angular/router';
import {TranslocoPipe} from '@jsverse/transloco';
import {LocalStorageService} from '../../../service/local-storage.service';
import {MenuService} from '../layout-menu/service/app.menu.service';
import {AppSidebarComponent} from '../layout-sidebar/app.sidebar.component';
import {AppTopBarComponent} from '../layout-topbar/app.topbar.component';

// Isolate the routed view so changes in the drawer don't recheck a whole book grid.
@Component({
  selector: 'app-layout-page',
  imports: [RouterOutlet],
  template: '<router-outlet />'
})
class LayoutPageComponent {
  readonly changeDetector = inject(ChangeDetectorRef);
}

@Component({
  selector: 'app-layout',
  imports: [LayoutPageComponent, AppSidebarComponent, AppTopBarComponent, CdkTrapFocus, TranslocoPipe],
  templateUrl: './app.layout.component.html',
  host: {'(document:keydown.escape)': 'onEscape($event)'}
})
export class AppLayoutComponent {
  protected readonly drawerOpen = signal(false);
  private readonly document = inject(DOCUMENT);
  private readonly injector = inject(Injector);
  private readonly drawer = viewChild.required<ElementRef<HTMLElement>>('drawer');
  private readonly page = viewChild.required(LayoutPageComponent);
  private readonly destroyRef = inject(DestroyRef);
  private readonly zone = inject(NgZone);
  private opener?: HTMLButtonElement;
  private drawerSession = 0;

  constructor() {
    const width = inject(LocalStorageService).get<number>('sidebarWidth') ?? 225;
    this.document.documentElement.style.setProperty('--sidebar-width', width + 'px');

    const router = inject(Router);
    inject(MenuService).navigationRequested.pipe(takeUntilDestroyed()).subscribe(({url, extras}) => {
      const currentUrl = router.url;
      this.closeDrawer(() => {
        if (currentUrl === router.url) void router.navigateByUrl(url, extras);
      });
    });

    router.events.pipe(takeUntilDestroyed()).subscribe(event => {
      // Reselecting the current page produces NavigationSkipped.
      if (event instanceof NavigationEnd || event instanceof NavigationSkipped) {
        this.closeDrawer();
      }
    });
  }

  protected openDrawer(button: HTMLButtonElement): void {
    this.drawerSession++;
    this.opener = button;
    this.page().changeDetector.detach();
    this.drawerOpen.set(true);
  }

  protected closeDrawer(onClosed?: () => void): void {
    if (!this.drawerOpen()) return;
    const session = this.drawerSession;
    this.drawerOpen.set(false);
    afterNextRender(async () => {
      this.opener?.focus({preventScroll: true});
      // Start rendering the next page only once the slide finishes. With reduced
      // motion there are no transitions to wait for.
      const transitions = this.drawer().nativeElement.getAnimations?.() ?? [];
      await Promise.allSettled(transitions.map(animation => animation.finished));
      if (this.destroyRef.destroyed || session !== this.drawerSession) return;
      this.zone.run(() => {
        this.page().changeDetector.reattach();
        onClosed?.();
      });
    }, {injector: this.injector});
  }

  protected onEscape(event: Event): void {
    if (!this.drawerOpen() || event.defaultPrevented) return;
    // Item menus and dialogs handle their own Escape first.
    if (this.document.querySelector('.sidebar-popup, .p-dialog')) return;
    this.closeDrawer();
  }
}
