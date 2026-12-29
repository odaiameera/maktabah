import {Injectable, NgZone, inject} from '@angular/core';
import {BehaviorSubject} from 'rxjs';

export interface TtsState {
  supported: boolean;
  active: boolean;
  paused: boolean;
  rate: number;
  currentSegment: string;
  segmentIndex: number;
  totalSegments: number;
}

/**
 * Bilingual (Arabic + English/multilingual) Web Speech Read-Aloud engine for Maktabah's
 * EPUB and PDF study readers. Automatically detects Arabic script per sentence so mixed
 * bilingual books switch cleanly between Arabic and English voices.
 */
@Injectable({
  providedIn: 'root'
})
export class ReaderTtsService {
  private readonly zone = inject(NgZone);
  private readonly RATES = [0.8, 1.0, 1.25, 1.5, 1.75, 2.0];
  private readonly ARABIC_SCRIPT = /\p{Script=Arabic}/u;
  private restartOnResume = false;

  private segments: string[] = [];
  private currentIdx = 0;
  private generationId = 0;
  private onCompleteNextPage?: () => void;

  private readonly stateSubject = new BehaviorSubject<TtsState>({
    supported: typeof window !== 'undefined' && 'speechSynthesis' in window,
    active: false,
    paused: false,
    rate: 1.0,
    currentSegment: '',
    segmentIndex: 0,
    totalSegments: 0
  });

  readonly state$ = this.stateSubject.asObservable();

  get state(): TtsState {
    return this.stateSubject.value;
  }

  speakText(rawText: string, onCompleteNextPage?: () => void): void {
    if (!this.state.supported) return;
    const cleaned = (rawText || '').replace(/[^\S\r\n]+/g, ' ').trim();
    if (!cleaned) return;

    this.stop();
    this.onCompleteNextPage = onCompleteNextPage;
    this.segments = this.splitIntoSentences(cleaned);
    if (this.segments.length === 0) return;

    this.currentIdx = 0;
    this.generationId++;
    this.speakCurrentSegment(this.generationId);
  }

  togglePause(): void {
    if (!this.state.supported || !this.state.active) return;
    const synth = window.speechSynthesis;
    if (this.state.paused) {
      if (this.restartOnResume) {
        this.generationId++;
        synth.cancel();
        this.speakCurrentSegment(this.generationId);
      } else {
        synth.resume();
        this.patchState({paused: false});
      }
    } else {
      synth.pause();
      this.patchState({paused: true});
    }
  }

  nextSegment(): void {
    if (!this.state.active) return;
    if (this.currentIdx + 1 < this.segments.length) {
      this.currentIdx++;
      this.generationId++;
      window.speechSynthesis.cancel();
      this.speakCurrentSegment(this.generationId);
    } else if (this.onCompleteNextPage) {
      const cb = this.onCompleteNextPage;
      this.stop();
      cb();
    } else {
      this.stop();
    }
  }

  prevSegment(): void {
    if (!this.state.active) return;
    this.currentIdx = Math.max(0, this.currentIdx - 1);
    this.generationId++;
    window.speechSynthesis.cancel();
    this.speakCurrentSegment(this.generationId);
  }

  cycleRate(): void {
    const idx = this.RATES.indexOf(this.state.rate);
    const nextRate = this.RATES[(idx + 1) % this.RATES.length];
    this.patchState({rate: nextRate});
    if (this.state.active && this.state.paused) {
      this.restartOnResume = true;
    } else if (this.state.active) {
      this.generationId++;
      window.speechSynthesis.cancel();
      this.speakCurrentSegment(this.generationId);
    }
  }

  stop(): void {
    this.generationId++;
    this.onCompleteNextPage = undefined;
    if (this.state.supported) {
      try {
        window.speechSynthesis.cancel();
      } catch {
        // Ignore browser synthesis teardown quirks
      }
    }
    this.segments = [];
    this.currentIdx = 0;
    this.patchState({
      active: false,
      paused: false,
      currentSegment: '',
      segmentIndex: 0,
      totalSegments: 0
    });
  }

  private speakCurrentSegment(gen: number): void {
    if (gen !== this.generationId || this.currentIdx >= this.segments.length) {
      this.stop();
      return;
    }

    // cancel() drops queued utterances but does not reset Web Speech's global pause flag.
    this.restartOnResume = false;
    if (window.speechSynthesis.paused) window.speechSynthesis.resume();
    const sentence = this.segments[this.currentIdx];
    const utterance = new SpeechSynthesisUtterance(sentence);
    const isArabic = this.ARABIC_SCRIPT.test(sentence);
    utterance.lang = isArabic ? 'ar' : 'en';
    utterance.rate = this.state.rate;

    const voice = this.pickBestVoice(isArabic ? 'ar' : 'en');
    if (voice) {
      utterance.voice = voice;
      utterance.lang = voice.lang;
    }

    this.patchState({
      active: true,
      paused: false,
      currentSegment: sentence,
      segmentIndex: this.currentIdx + 1,
      totalSegments: this.segments.length
    });

    utterance.onend = () => {
      this.zone.run(() => {
        if (gen !== this.generationId) return;
        if (this.currentIdx + 1 < this.segments.length) {
          this.currentIdx++;
          this.speakCurrentSegment(gen);
        } else if (this.onCompleteNextPage) {
          const cb = this.onCompleteNextPage;
          this.stop();
          cb();
        } else {
          this.stop();
        }
      });
    };

    utterance.onerror = (ev) => {
      if (ev.error === 'canceled' || ev.error === 'interrupted') {
        return;
      }
      this.zone.run(() => {
        if (gen === this.generationId) {
          this.stop();
        }
      });
    };

    window.speechSynthesis.speak(utterance);
  }

  private pickBestVoice(langPrefix: string): SpeechSynthesisVoice | null {
    try {
      const voices = window.speechSynthesis.getVoices() || [];
      const matching = voices.filter(v => v.lang.toLowerCase().startsWith(langPrefix));
      if (matching.length === 0) return null;
      return matching.find(v => /natural|neural|google|microsoft|apple/i.test(v.name)) || matching[0];
    } catch {
      return null;
    }
  }

  private splitIntoSentences(text: string): string[] {
    const rawParts = text.split(/[\r\n]+|(?<=[.!?؟۔؛])\s+/);
    const out: string[] = [];
    for (const part of rawParts) {
      const trimmed = part.trim();
      if (!trimmed) continue;
      if (trimmed.length <= 260) {
        out.push(trimmed);
      } else {
        // Break overly long unpunctuated paragraphs into ~200-char breath chunks
        const words = trimmed.split(/\s+/);
        let buf = '';
        for (const w of words) {
          if (buf.length + w.length + 1 > 220 && buf.length > 0) {
            out.push(buf);
            buf = w;
          } else {
            buf = buf ? `${buf} ${w}` : w;
          }
        }
        if (buf) out.push(buf);
      }
    }
    return out;
  }

  private patchState(partial: Partial<TtsState>): void {
    this.stateSubject.next({...this.stateSubject.value, ...partial});
  }
}