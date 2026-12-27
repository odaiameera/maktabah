import {Component, inject, Input} from '@angular/core';
import {TranslocoDirective} from '@jsverse/transloco';
import {ReaderPreferencesService} from '../reader-preferences.service';
import {PerBookSetting, UserSettings} from '../../user-management/user.service';

@Component({
  selector: 'app-settings-application-mode',
  templateUrl: './settings-application-mode.component.html',
  standalone: true,
  styleUrls: ['./settings-application-mode.component.scss'],
  imports: [TranslocoDirective]
})
export class SettingsApplicationModeComponent {
  @Input({required: true}) userSettings!: UserSettings;

  private readonly readerPreferencesService = inject(ReaderPreferencesService);

  readonly formats = [
    {key: 'pdf', label: 'pdfLabel', description: 'pdfDesc', icon: 'pi-file-pdf'},
    {key: 'epub', label: 'ebookLabel', description: 'ebookDesc', icon: 'pi-book'},
    {key: 'cbx', label: 'comicLabel', description: 'comicDesc', icon: 'pi-images'},
    {key: 'newPdf', label: 'streamingPdfLabel', description: 'streamingPdfDesc', icon: 'pi-cloud'}
  ] as const;

  readonly scopes = [
    {key: 'Global', label: 'defaultOverride'},
    {key: 'Individual', label: 'bookSpecific'}
  ] as const;

  scopeFor(format: keyof PerBookSetting): string {
    return this.userSettings.perBookSetting?.[format] ?? 'Individual';
  }

  setScope(format: keyof PerBookSetting, scope: 'Global' | 'Individual'): void {
    if (this.scopeFor(format) === scope) return;
    this.readerPreferencesService.updatePreference(['perBookSetting', format], scope);
  }
}
