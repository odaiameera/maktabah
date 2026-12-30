import {DestroyRef, Injectable, NgZone, inject, signal} from '@angular/core';
import {BehaviorSubject, Subject} from 'rxjs';
import {NarrationMode, RealtimeNarrationService} from './realtime-narration.service';

interface Passage {
  bookId: number;
  text: string;
  scope: 'selection' | 'page' | 'section';
  nextDevicePage?: () => void;
}

type SpeechLanguage = 'en' | 'ar';

function savedVoice(lang: SpeechLanguage): string {
  try {
    return localStorage.getItem(`maktabah.tts.voice.${lang}`) ?? '';
  } catch {
    return '';
  }
}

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
  private segmentStarted?: () => void;
  private segmentFailed?: () => void;
  readonly beforeSelection = new Subject<number>();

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
  readonly voices = signal<Record<SpeechLanguage, SpeechSynthesisVoice[]>>({en: [], ar: []});
  private readonly preferences = signal({en: savedVoice('en'), ar: savedVoice('ar')});

  constructor() {
    if (!this.state.supported) return;
    const synth = window.speechSynthesis;
    const refresh = () => this.refreshVoices();
    synth.addEventListener?.('voiceschanged', refresh);
    inject(DestroyRef).onDestroy(() => synth.removeEventListener?.('voiceschanged', refresh));
    refresh();
  }

  /** Invalidate pending PDF extraction and delayed page turns on stop or a new selection. */
  get playbackId(): number {
    return this.generationId;
  }

  get state(): TtsState {
    return this.stateSubject.value;
  }

  readonly narration = inject(RealtimeNarrationService);
  readonly passage = signal<Passage | null>(null);

  /** A selection alone never sends text or starts a paid request. */
  offer(bookId: number, text: string, scope: Passage['scope'], nextDevicePage?: () => void): void {
    if (!text?.trim()) return;
    if (scope === 'selection') this.beforeSelection.next(bookId);
    this.stop();
    this.passage.set({bookId, text, scope, nextDevicePage});
  }

  playDevice(): void {
    const passage = this.passage();
    if (passage) this.speakText(passage.text, passage.nextDevicePage);
  }

  playCloud(mode: NarrationMode): void {
    const p = this.passage();
    if (!p || (mode === 'EXPLAIN' && p.scope !== 'selection')) return;
    const parts = mode === 'READ' ? this.readingParts(p.text) : [p.text];
    this.narration.play(p.bookId, mode, parts);
  }

  private readingParts(text: string): string[] {
    // Keep indentation intact in examples; don't turn visual line breaks in prose into pauses.
    const code = /(?:^|\n)[ \t]*(?:def |class |for .+ in |if .+:|while .+:|from \S+ import |import |print\s*\(|>>> |\w+\s*=)/u;
    const keepLayout = code.test(text);
    let rest = keepLayout ? text : this.joinWrappedLines(text);
    const parts: string[] = [];
    while (rest.length > 900) {
      const head = rest.slice(0, 900);
      const sentence = Array.from(head.matchAll(/[.!?؟۔](?=\s)|\n/gu)).at(-1);
      let cut = sentence && sentence.index > 400 ? sentence.index + 1 : head.lastIndexOf(' ');
      if (cut < 1) cut = /[\uD800-\uDBFF]$/.test(head) ? 899 : 900;
      const part = rest.slice(0, cut).trimEnd();
      if (part.trim()) parts.push(part);
      rest = rest.slice(cut).replace(/^\r?\n/, '');
      if (!keepLayout) rest = rest.trimStart();
    }
    if (rest.trim()) parts.push(rest);
    return parts;
  }

  speakText(rawText: string, onCompleteNextPage?: () => void, onStarted?: () => void, onFailed?: () => void): void {
    if (!this.state.supported) return;
    const cleaned = (rawText || '').replace(/[^\S\r\n]+/g, ' ').trim();
    if (!cleaned) return;

    this.stop();
    this.refreshVoices();
    this.onCompleteNextPage = onCompleteNextPage;
    this.segmentStarted = onStarted;
    this.segmentFailed = onFailed;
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

  preferredVoice(lang: SpeechLanguage): string {
    const uri = this.preferences()[lang];
    return this.voices()[lang].some(voice => voice.voiceURI === uri) ? uri : '';
  }

  setVoice(lang: SpeechLanguage, uri: string): void {
    if (uri && !this.voices()[lang].some(voice => voice.voiceURI === uri)) return;
    this.preferences.update(current => ({...current, [lang]: uri}));
    try {
      localStorage.setItem(`maktabah.tts.voice.${lang}`, uri);
    } catch {
      // Private browsing may block storage; the in-memory preference still works.
    }
    if (lang === this.languageOf(this.state.currentSegment)) this.restartSegment();
  }

  private languageOf(text: string): SpeechLanguage {
    return this.ARABIC_SCRIPT.test(text) ? 'ar' : 'en';
  }

  cycleRate(): void {
    const idx = this.RATES.indexOf(this.state.rate);
    const nextRate = this.RATES[(idx + 1) % this.RATES.length];
    this.patchState({rate: nextRate});
    this.restartSegment();
  }

  private restartSegment(): void {
    if (this.state.active && this.state.paused) {
      this.restartOnResume = true;
    } else if (this.state.active) {
      this.generationId++;
      window.speechSynthesis.cancel();
      this.speakCurrentSegment(this.generationId);
    }
  }

  stop(): void {
    this.narration.stop();
    this.passage.set(null);
    this.generationId++;
    this.onCompleteNextPage = undefined;
    this.segmentStarted = undefined;
    this.segmentFailed = undefined;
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
    const lang = this.languageOf(sentence);
    utterance.lang = lang;
    utterance.rate = this.state.rate;

    const choices = this.voices()[lang];
    const voice = choices.find(v => v.voiceURI === this.preferences()[lang]) ?? choices[0];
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

    utterance.onstart = () => this.zone.run(() => {
      if (gen !== this.generationId) return;
      this.segmentStarted?.();
      this.segmentStarted = undefined;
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
          const failed = this.segmentFailed;
          this.stop();
          failed?.();
        }
      });
    };

    window.speechSynthesis.speak(utterance);
  }

  private voiceScore(voice: SpeechSynthesisVoice): number {
    // Vendor names alone tell us nothing about quality. Don't switch a local reader online.
    const enhanced = /\b(natural|neural|premium|enhanced)\b/i.test(voice.name);
    return (voice.localService ? 4 : 0) + (enhanced ? 2 : 0) + (voice.default ? 1 : 0);
  }

  private refreshVoices(): void {
    try {
      const voices = window.speechSynthesis.getVoices();
      const options = (lang: SpeechLanguage) => voices
        .filter(v => v.lang.toLowerCase().split(/[-_]/)[0] === lang)
        .sort((a, b) => this.voiceScore(b) - this.voiceScore(a));
      this.voices.set({en: options('en'), ar: options('ar')});
    } catch {
      // A language hint works even when the browser doesn't expose its voices.
      this.voices.set({en: [], ar: []});
    }
  }

  private joinWrappedLines(text: string): string {
    // PDF.js marks every visual line with a newline. Keep paragraph, list and language breaks.
    const lines = text.split(/\r\n?|\n/).map(line => line.trim());
    return lines.map((line, i) => {
      if (!i) return line;
      const prev = lines[i - 1];
      if (!prev || !line || /^(?:[•‣▪*-]|\d+[.)])\s/u.test(line)
        || this.ARABIC_SCRIPT.test(prev) !== this.ARABIC_SCRIPT.test(line)) {
        return '\n' + line;
      }
      // A soft hyphen was only for layout. Keep real hyphens in compound words.
      return /[\p{L}\p{M}][\u00ad-]$/u.test(prev) && /^\p{L}/u.test(line) ? line : ' ' + line;
    }).join('').replace(/\u00ad/g, '');
  }

  private splitIntoSentences(text: string): string[] {
    const parts = this.joinWrappedLines(text).split(/\n+|(?<=[.!?؟۔]["'’”»)]?)(?<!\b(?:Dr|Mr|Mrs|Ms|Prof|e\.g|i\.e)\.)\s+/iu);
    const out: string[] = [];
    for (let part of parts) {
      // Bound long utterances for Web Speech, preferring a pause already in the prose.
      while (part.length > 260) {
        const clause = Array.from(part.slice(0, 221).matchAll(/[,،;؛:—]\s/gu)).at(-1);
        const cut = clause && clause.index >= 90 ? clause.index + 1 : part.lastIndexOf(' ', 220);
        if (cut < 1) break;
        out.push(part.slice(0, cut));
        part = part.slice(cut).trimStart();
      }
      if (part) out.push(part);
    }
    return out;
  }

  private patchState(partial: Partial<TtsState>): void {
    this.stateSubject.next({...this.stateSubject.value, ...partial});
  }
}
