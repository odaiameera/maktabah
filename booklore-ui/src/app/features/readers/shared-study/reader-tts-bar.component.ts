import {Component, inject} from '@angular/core';
import {CommonModule} from '@angular/common';
import {ReaderNarrationComponent} from './reader-narration.component';
import {ReaderTtsService} from './reader-tts.service';
import {ReaderIconComponent} from '../ebook-reader/shared/icon.component';

@Component({
  selector: 'app-reader-tts-bar',
  standalone: true,
  imports: [CommonModule, ReaderIconComponent, ReaderNarrationComponent],
  template: `
    <app-reader-narration />
    @if ((tts.state$ | async); as st) {
      @if (st.active) {
        <div class="tts-floating-pill" role="region" aria-label="Read Aloud Controls">
          <div class="tts-excerpt" dir="auto" [title]="st.currentSegment">
            <app-reader-icon name="volume" [size]="15"></app-reader-icon>
            <span class="tts-text">{{ st.currentSegment }}</span>
          </div>
          <div class="tts-controls">
            <span class="tts-counter">{{ st.segmentIndex }}/{{ st.totalSegments }}</span>
            <button type="button" class="tts-btn" (click)="tts.prevSegment()" title="Previous sentence">
              <app-reader-icon name="chevron-left" [size]="15"></app-reader-icon>
            </button>
            <button type="button" class="tts-btn primary" (click)="tts.togglePause()" [title]="st.paused ? 'Resume' : 'Pause'">
              <app-reader-icon [name]="st.paused ? 'play' : 'pause'" [size]="15"></app-reader-icon>
            </button>
            <button type="button" class="tts-btn" (click)="tts.nextSegment()" title="Next sentence">
              <app-reader-icon name="chevron-right" [size]="15"></app-reader-icon>
            </button>
            <button type="button" class="tts-rate-btn" (click)="tts.cycleRate()" title="Playback speed">
              {{ st.rate }}×
            </button>
            <details #picker tabindex="-1" (keydown.escape)="picker.open = false">
              <summary class="tts-rate-btn" title="Reading voices">Voices</summary>
              <div class="tts-voices">
                @for (language of languages; track language.code) {
                  @let choices = tts.voices()[language.code];
                  @let selected = tts.preferredVoice(language.code);
                  <label>
                    {{ language.name }}
                    <select #menu [disabled]="!choices.length" (change)="tts.setVoice(language.code, menu.value)">
                      <option value="" [selected]="!selected">
                        {{ choices.length ? 'Auto · ' + voiceLabel(choices[0]) : 'Browser default' }}
                      </option>
                      @for (voice of choices; track $index) {
                        <option [value]="voice.voiceURI" [selected]="selected === voice.voiceURI">
                          {{ voiceLabel(voice) }}
                        </option>
                      }
                    </select>
                  </label>
                }
                <small>Online voices may send text to the voice provider.</small>
              </div>
            </details>
            <button type="button" class="tts-btn close" (click)="tts.stop()" title="Stop reading">
              <app-reader-icon name="close" [size]="14"></app-reader-icon>
            </button>
          </div>
        </div>
      }
    }
  `,
  styles: [`
    :host(.book-paused) { --reader-panel-bottom: calc(70px + env(safe-area-inset-bottom)); }

    @media (min-width: 1024px) {
      :host(.aside-open) { --reader-audio-center: calc(50% - 200px); }
    }

    .tts-floating-pill {
      position: fixed;
      bottom: var(--reader-panel-bottom, 62px);
      left: var(--reader-audio-center, 50%);
      transform: translateX(-50%);
      z-index: 9500;
      display: flex;
      align-items: center;
      gap: 0.85rem;
      max-width: min(640px, calc(100vw - 24px));
      padding: 0.5rem 0.85rem;
      border-radius: 999px;
      background: rgba(20, 34, 28, 0.94);
      color: #f7f5ee;
      border: 1px solid rgba(255, 255, 255, 0.14);
      box-shadow: 0 14px 36px rgba(0, 0, 0, 0.35);
      backdrop-filter: blur(12px);
    }

    .tts-excerpt {
      display: flex;
      align-items: center;
      gap: 0.45rem;
      min-width: 0;
      flex: 1;
      font-size: 0.82rem;
      opacity: 0.92;
    }

    .tts-text {
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
      max-width: 310px;
    }

    .tts-controls {
      display: flex;
      align-items: center;
      gap: 0.3rem;
      flex-shrink: 0;
    }

    summary { list-style: none; }
    summary::-webkit-details-marker { display: none; }
    details[open] summary { background: #2f6b53; }

    .tts-voices {
      position: absolute;
      bottom: calc(100% + 8px);
      right: 0;
      box-sizing: border-box;
      width: min(340px, 100%);
      max-height: 60vh;
      overflow: auto;
      display: grid;
      gap: 12px;
      padding: 16px;
      border-radius: 16px;
      background: #14221c;
      box-shadow: 0 8px 24px #0003;
      font-size: 0.85rem;
      text-align: start;

      grid-template-columns: minmax(0, 1fr);
    }

    .tts-voices label { display: grid; min-width: 0; gap: 5px; }
    .tts-voices small { color: #c9d6cf; line-height: 1.4; }
    .tts-voices select {
      width: 100%;
      min-width: 0;
      font: inherit;
      padding: 8px;
      color: inherit;
      background: #253a30;
      border: 1px solid #ffffff40;
      border-radius: 8px;
    }

    .tts-counter {
      font-size: 0.72rem;
      opacity: 0.7;
      margin-right: 0.25rem;
      font-variant-numeric: tabular-nums;
    }

    .tts-btn,
    .tts-rate-btn {
      display: inline-flex;
      align-items: center;
      justify-content: center;
      border: none;
      background: rgba(255, 255, 255, 0.08);
      color: inherit;
      cursor: pointer;
      border-radius: 999px;
      transition: background 0.15s ease;

    }

    .tts-btn:hover,
    .tts-rate-btn:hover {
      background: rgba(255, 255, 255, 0.18);
    }

    .tts-btn {
      width: 28px;
      height: 28px;

    }

    .tts-btn.primary {
      background: #2f6b53;
      color: #fff;
    }

    .tts-btn.close:hover {
      background: rgba(239, 68, 68, 0.35);
    }

    .tts-rate-btn {
      height: 28px;
      padding: 0 0.55rem;
      font-size: 0.74rem;
      font-weight: 600;
    }

    @media (max-width: 640px) {
      .tts-text {
        max-width: 120px;
      }
    }

    @media (max-width: 480px) {
      .tts-floating-pill {
        width: calc(100vw - 24px);
        box-sizing: border-box;
        flex-direction: column;
        align-items: stretch;
        gap: 8px;
        border-radius: 18px;
      }
      .tts-controls { justify-content: space-between; }
      .tts-text { max-width: none; }
      .tts-voices select { font-size: 16px; }
    }

    @media (max-width: 360px) {
      .tts-counter { display: none; }
    }
  `]
})
export class ReaderTtsBarComponent {
  protected readonly tts = inject(ReaderTtsService);
  protected readonly languages = [{code: 'en', name: 'English'}, {code: 'ar', name: 'Arabic'}] as const;

  protected voiceLabel(voice: SpeechSynthesisVoice): string {
    const name = voice.name.replace(/ - (English|Arabic) \([^)]+\)$/, '');
    return `${voice.localService ? '' : 'online · '}${name} · ${voice.lang}`;
  }
}
