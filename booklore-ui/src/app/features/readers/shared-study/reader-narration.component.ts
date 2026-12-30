import {Component, inject} from '@angular/core';
import {ReaderIconComponent} from '../ebook-reader/shared/icon.component';
import {ReaderTtsService} from './reader-tts.service';

@Component({
  selector: 'app-reader-narration',
  standalone: true,
  imports: [ReaderIconComponent],
  template: `
    @if (tts.passage(); as p) {
      @let state = player.status();
      @let active = state === 'loading' || state === 'playing' || state === 'paused';
      <section class="listen-panel" aria-label="Read aloud" tabindex="-1" (keydown.escape)="tts.stop()">
        <header>
          <app-reader-icon name="volume" [size]="17"></app-reader-icon>
          <strong>{{ p.scope === 'selection' ? 'Selected text' : p.scope === 'page' ? 'This page' : 'This section' }}</strong>
          <button type="button" class="dismiss" aria-label="Close and stop reading" (click)="tts.stop()">
            <app-reader-icon name="close" [size]="15"></app-reader-icon>
          </button>
        </header>
        <p dir="auto" class="excerpt">{{ p.text.slice(0, 200) }}{{ p.text.length > 200 ? '…' : '' }}</p>
        @if (player.transcript(); as explanation) {
          <details open>
            <summary>Explanation transcript</summary>
            <p class="transcript" dir="auto" tabindex="0">{{ explanation }}</p>
          </details>
        }
        @if (state === 'error') {
          <p class="error" role="alert">{{ player.error() }} @if (tts.state.supported) { Try Device voice to read instead. }</p>
        }
        @if (active) {
          <div class="actions">
            <span class="progress" role="status">{{ state === 'paused' ? 'Paused' : state === 'loading' ? 'Connecting…'
              : player.mode() === 'EXPLAIN' ? 'Explaining' : 'Reading' }} · OpenAI</span>
            <button type="button" (click)="player.togglePause()">{{ state === 'paused' ? 'Resume' : 'Pause' }}</button>
            <button type="button" (click)="player.stop()">Stop</button>
          </div>
        } @else {
          <div class="actions">
            <button type="button" class="primary" (click)="tts.playCloud('READ')">Read with OpenAI</button>
            @if (p.scope === 'selection') {
              <button type="button" [disabled]="p.text.length > 4000" (click)="tts.playCloud('EXPLAIN')">Explain aloud</button>
            }
            @if (tts.state.supported) {
              <button type="button" (click)="tts.playDevice()">Device voice</button>
            }
          </div>
          @if (p.scope === 'selection' && p.text.length > 4000) {
            <small>To explain, select up to 4,000 characters.</small>
          }
        }
        <small>OpenAI receives this {{ p.scope }} and uses API credits for AI speech. Device voice uses no OpenAI credits.</small>
      </section>
    }
  `,
  styles: [`
    .listen-panel {
      position: fixed;
      z-index: 9510;
      bottom: var(--reader-panel-bottom, max(56px, calc(env(safe-area-inset-bottom) + 18px)));
      left: var(--reader-audio-center, 50%);
      transform: translateX(-50%);
      box-sizing: border-box;
      width: min(488px, calc(100vw - 24px));
      max-height: calc(100dvh - 90px);
      overflow: auto;
      padding: 12px 16px 16px;
      color: #f7f5ee;
      background: #14251ffc;
      border: 1px solid #ffffff29;
      border-radius: 20px;
      box-shadow: 0 14px 38px #0005;
      text-align: start;
      font: 14px/1.45 system-ui, sans-serif;
    }
    header, .actions, button { display: flex; align-items: center; gap: 8px; }
    header { color: #b7efd1; }
    .actions { flex-wrap: wrap; margin-top: 12px; }
    .progress { flex: 1; font-size: 13px; }
    button {
      color: inherit;
      background: #ffffff17;
      border: 1px solid transparent;
      border-radius: 12px;
      cursor: pointer;
      font: 600 13px/1.25 system-ui, sans-serif;
      padding: 9px 13px;
      justify-content: center;
      min-height: 40px;
    }
    button:hover, button:focus-visible { border-color: #b7efd1; }
    button:disabled { opacity: .5; cursor: default; }
    .primary { color: #122e22; background: #abebc8; }
    .dismiss { margin-inline-start: auto; padding: 8px; background: transparent; min-height: 32px; }
    p { margin: 6px 0 0; overflow-wrap: anywhere; white-space: pre-wrap; }
    .excerpt { display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
    details { margin-top: 10px; padding: 10px; background: #ffffff0d; border-radius: 10px; }
    summary { cursor: pointer; color: #b7efd1; font-weight: 600; }
    .transcript { overflow: auto; line-height: 1.5; max-height: 16lh; scrollbar-color: #b7efd1 #ffffff0d; }
    @media (max-height: 780px) { .transcript { max-height: 10lh; } }
    @media (max-height: 620px) { .transcript { max-height: 5lh; } }
    .error { color: #ffd1b9; }
    small { display: block; color: #bccdc5; font-size: 12px; margin-top: 10px; }
    @media (max-width: 478px) {
      .actions button { flex: 1; padding-inline: 8px; min-height: 44px; }
      .actions .primary, .progress { flex-basis: 100%; }
    }
  `]
})
export class ReaderNarrationComponent {
  protected readonly tts = inject(ReaderTtsService);
  protected readonly player = this.tts.narration;
}
