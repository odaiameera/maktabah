import {Component, inject} from '@angular/core';
import {CommonModule} from '@angular/common';
import {ReaderTtsService} from './reader-tts.service';
import {ReaderIconComponent} from '../ebook-reader/shared/icon.component';

@Component({
  selector: 'app-reader-tts-bar',
  standalone: true,
  imports: [CommonModule, ReaderIconComponent],
  template: `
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
            <button type="button" class="tts-btn close" (click)="tts.stop()" title="Stop reading">
              <app-reader-icon name="close" [size]="14"></app-reader-icon>
            </button>
          </div>
        </div>
      }
    }
  `,
  styles: [`
    .tts-floating-pill {
      position: fixed;
      bottom: 62px;
      left: 50%;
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

      &:hover {
        background: rgba(255, 255, 255, 0.18);
      }
    }

    .tts-btn {
      width: 28px;
      height: 28px;

      &.primary {
        background: #2f6b53;
        color: #fff;
      }

      &.close:hover {
        background: rgba(239, 68, 68, 0.35);
      }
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
  `]
})
export class ReaderTtsBarComponent {
  protected readonly tts = inject(ReaderTtsService);
}
