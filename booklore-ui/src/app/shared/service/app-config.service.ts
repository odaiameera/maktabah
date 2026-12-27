import {DOCUMENT, isPlatformBrowser} from '@angular/common';
import {effect, inject, Injectable, PLATFORM_ID, signal} from '@angular/core';
import {$t} from '@primeuix/themes';
import Aura from '@primeuix/themes/aura';
import {FaviconService} from '../layout/component/theme-configurator/favicon-service';
import {libraryTheme, LibraryTheme, primaryScale, SURFACES} from '../layout/component/theme-palette-extend';

@Injectable({providedIn: 'root'})
export class AppConfigService {
  private readonly storageKey = 'appConfigState';
  private readonly document = inject(DOCUMENT);
  private readonly favicon = inject(FaviconService);
  private readonly browser = isPlatformBrowser(inject(PLATFORM_ID));
  readonly appState = signal(this.loadAppState());

  constructor() {
    this.document.documentElement.classList.add('p-dark');
    if (!this.browser) return;

    // Apply the stored theme before the first paint, then react to user selections.
    const initial = this.appState();
    this.applyTheme(initial);
    let previous = initial;
    effect(() => {
      const current = this.appState();
      if (current === previous) return;
      previous = current;
      this.applyTheme(current);
      try {
        localStorage.setItem(this.storageKey, JSON.stringify(current));
      } catch {
        // Private browsing may allow a theme change only for this session.
      }
    });
  }

  private loadAppState(): LibraryTheme {
    if (!this.browser) return libraryTheme();
    try {
      return libraryTheme(JSON.parse(localStorage.getItem(this.storageKey) ?? 'null'));
    } catch {
      return libraryTheme();
    }
  }

  private applyTheme({primary, surface}: LibraryTheme): void {
    this.document.documentElement.classList.toggle('paper', surface === 'light');
    const scale = primaryScale(primary, surface);
    const preset = {
      semantic: {
        primary: scale,
        colorScheme: {
          dark: {
            primary: {
              color: '{primary.400}',
              contrastColor: '{surface.900}',
              hoverColor: '{primary.300}',
              activeColor: '{primary.200}'
            },
            highlight: {
              background: 'color-mix(in srgb, {primary.400}, transparent 84%)',
              focusBackground: 'color-mix(in srgb, {primary.400}, transparent 76%)',
              color: '{surface.0}',
              focusColor: '{surface.0}'
            }
          }
        }
      }
    };
    $t().preset(Aura).preset(preset).surfacePalette(SURFACES[surface]).use({useDefaultOptions: true});
    this.favicon.updateFavicon(scale[400]);
  }
}
