import {Component, computed, inject} from '@angular/core';
import {TranslocoDirective} from '@jsverse/transloco';
import {AppConfigService} from '../../../service/app-config.service';
import {accent, PRIMARY_NAMES, Primary, SURFACES, Surface} from '../theme-palette-extend';

@Component({
  selector: 'app-theme-configurator',
  templateUrl: './theme-configurator.component.html',
  styleUrl: './theme-configurator.component.scss',
  imports: [TranslocoDirective]
})
export class ThemeConfiguratorComponent {
  protected readonly theme = inject(AppConfigService).appState;
  protected readonly surfaces = Object.entries(SURFACES).map(([name, palette]) => ({name: name as Surface, palette}));
  protected readonly colors = computed(() => PRIMARY_NAMES.map(name => ({
    name, color: accent(name, this.theme().surface)
  })));
  protected readonly accent = accent;

  protected choose(choice: {primary: Primary} | {surface: Surface}): void {
    this.theme.update(state => ({...state, ...choice}));
  }
}
