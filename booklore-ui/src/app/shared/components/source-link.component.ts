import {Component} from '@angular/core';
import {TranslocoPipe} from '@jsverse/transloco';

// CI and Docker set this to the exact commit used to build the running app.
declare const MAKTABAH_REVISION: string;
const revision = typeof MAKTABAH_REVISION === 'undefined' ? 'develop' : MAKTABAH_REVISION;
export const SOURCE_URL = 'https://github.com/odaiameera/maktabah/tree/' + revision;

@Component({
  selector: 'app-source-link',
  imports: [TranslocoPipe],
  template: `
    <a [href]="sourceUrl" target="_blank" rel="noopener noreferrer">
      {{ 'layout.topbar.source' | transloco }} · AGPLv3
    </a>
  `,
  styles: `
    :host { display: block; text-align: center; margin: 1rem 0 .25rem; }
    a { color: var(--text-secondary-color); font-size: .9rem; }
    a:hover, a:focus-visible { text-decoration: underline; color: var(--primary-color); }
  `
})
export class SourceLinkComponent {
  readonly sourceUrl = SOURCE_URL;
}
