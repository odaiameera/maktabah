import {HttpClient, HttpErrorResponse, HttpEventType} from '@angular/common/http';
import {DestroyRef, Injectable, inject, signal} from '@angular/core';
import {Subscription, tap} from 'rxjs';
import {API_CONFIG} from '../../../core/config/api-config';

export type NarrationMode = 'READ' | 'EXPLAIN';
type PlaybackState = 'idle' | 'loading' | 'playing' | 'paused' | 'ended' | 'error';
export interface NarrationChunk {
  text: string;
  onStart?: () => void;
  onFailure?: () => void;
  rate?: number;
}

type NextChunk = () => Promise<NarrationChunk | null>;
interface Batch {
  chunk: NarrationChunk;
  pending: number;
  complete: boolean;
  start?: number;
}
interface Playback {
  ctx: AudioContext;
  bookId: number;
  mode: NarrationMode;
  parts: string[];
  index: number;
  until: number;
  fetching: boolean;
  queue: Batch[];
  next?: NextChunk;
  onEnd?: () => void;
  ready?: NarrationChunk;
  failure?: string;
  failedChunk?: NarrationChunk;
  request?: Subscription;
  timer?: ReturnType<typeof setTimeout>;
  marker?: ReturnType<typeof setTimeout>;
}

/** Only Maktabah's authenticated endpoint is called. No microphone or OpenAI credential in the client. */
@Injectable({providedIn: 'root'})
export class RealtimeNarrationService {
  private readonly http = inject(HttpClient, {optional: true});
  private current?: Playback;
  readonly status = signal<PlaybackState>('idle');
  readonly mode = signal<NarrationMode>('READ');
  readonly transcript = signal('');
  readonly error = signal('');

  constructor() {
    inject(DestroyRef).onDestroy(() => this.stop());
  }

  play(bookId: number, mode: NarrationMode, parts: string[]): void {
    this.stop();
    this.mode.set(mode);
    if (!parts.length || parts.some(p => !p.trim() || p.length > (mode === 'READ' ? 1000 : 4000))
      || (mode === 'EXPLAIN' && parts.length > 1)) {
      this.fail('Please select a shorter passage.');
      return;
    }
    this.begin(bookId, mode, parts);
  }

  /** A lazy PDF source, not a bulk upload. Resolve at most one unit ahead of audible playback. */
  playSequence(bookId: number, next: NextChunk, onEnd: () => void): void {
    this.stop();
    this.mode.set('READ');
    this.begin(bookId, 'READ', [], next, onEnd);
  }

  private begin(bookId: number, mode: NarrationMode, parts: string[], next?: NextChunk, onEnd?: () => void): void {
    if (!this.http || typeof AudioContext === 'undefined') {
      this.fail('Streaming audio is unavailable in this browser.');
      return;
    }
    try {
      // Unlock sound on the user gesture, before submitting any paid request.
      const s: Playback = {ctx: new AudioContext(), bookId, mode, parts, index: 0, until: 0, queue: [], fetching: false, next, onEnd};
      this.current = s;
      this.status.set('loading');
      this.resume(s);
    } catch {
      this.fail('Could not start audio on this device.');
    }
  }

  stop(): void {
    this.release();
    this.status.set('idle');
    this.transcript.set('');
    this.error.set('');
  }

  togglePause(): void {
    const s = this.current;
    if (!s) return;
    if (this.status() === 'paused') {
      this.status.set(s.queue.length ? 'playing' : 'loading');
      this.resume(s);
    } else {
      this.status.set('paused');
      clearTimeout(s.timer);
      clearTimeout(s.marker);
      s.ctx.suspend().catch(() => {
        if (s === this.current) this.fail('Could not pause playback.');
      });
    }
  }

  private resume(s: Playback): void {
    s.ctx.resume().then(() => {
      this.markAudible(s);
      this.pump(s);
    }).catch(() => {
      if (s === this.current) this.fail('Your browser blocked audio playback.');
    });
  }

  private release(): void {
    const s = this.current;
    this.current = undefined;
    if (!s) return;
    clearTimeout(s.timer);
    clearTimeout(s.marker);
    s.request?.unsubscribe();
    void s.ctx.close().catch(() => undefined);
  }

  private fail(message: string): void {
    this.release();
    this.status.set('error');
    this.error.set(message);
  }

  private markAudible(s: Playback): void {
    if (s !== this.current || this.status() === 'paused') return;
    clearTimeout(s.marker);
    const head = s.queue[0];
    if (!head?.chunk.onStart || head.start === undefined) return;
    const delay = head.start - s.ctx.currentTime;
    if (delay > 0) {
      s.marker = setTimeout(() => this.markAudible(s), Math.max(12, delay * 1000));
    } else {
      this.started(head);
    }
  }

  private started(batch: Batch): void {
    const notify = batch.chunk.onStart;
    batch.chunk.onStart = undefined;
    notify?.();
  }

  private drain(s: Playback): void {
    while (s.queue[0]?.complete && !s.queue[0].pending) s.queue.shift();
    this.markAudible(s);
    this.pump(s);
  }

  private pump(s: Playback): void {
    if (s !== this.current || s.fetching || this.status() === 'paused' || !this.http) return;
    clearTimeout(s.timer);
    if (s.failure || (!s.ready && !s.next && s.index >= s.parts.length)) {
      if (!s.queue.length) {
        if (s.failure) {
          s.failedChunk?.onFailure?.();
          return this.fail(s.failure);
        }
        this.release();
        this.status.set('ended');
        s.onEnd?.();
      }
      return;
    }
    if (s.queue.length >= 2) return;
    const wait = s.until - s.ctx.currentTime - 8;
    if (wait > 0) {
      s.timer = setTimeout(() => this.pump(s), wait * 1000);
      return;
    }
    if (!s.queue.length) this.status.set('loading');
    if (s.next && !s.ready) {
      s.fetching = true;
      s.next().then(chunk => {
        if (s !== this.current) return;
        s.fetching = false;
        if (chunk) s.ready = chunk;
        else s.next = undefined;
        this.pump(s);
      }).catch(() => {
        if (s !== this.current) return;
        s.fetching = false;
        s.failure = 'Could not load the next paragraph. Try again or choose another page.';
        this.pump(s);
      });
      return;
    }
    const chunk = s.ready ?? {text: s.parts[s.index++]};
    s.ready = undefined;
    if (!chunk.text.trim() || chunk.text.length > (s.mode === 'READ' ? 1000 : 4000)) {
      return this.fail('Please select a shorter passage.');
    }
    const body = {mode: s.mode, text: chunk.text};
    const batch: Batch = {chunk, pending: 0, complete: false};
    s.queue.push(batch);
    s.fetching = true;
    const interrupted = (message: string) => {
      if (s !== this.current) return;
      if (!s.next) return this.fail(message);
      // Let the already scheduled audio drain even when the lookahead fails.
      s.failure = message;
      s.failedChunk = chunk;
      s.fetching = false;
      batch.complete = true;
      this.drain(s);
    };
    let cursor = 0;
    let audio = false;
    let done = false;
    s.request = this.http.post(`${API_CONFIG.BASE_URL}/api/v1/study/books/${s.bookId}/narration`, body, {
      observe: 'events', responseType: 'text', reportProgress: true, timeout: 150000
    }).pipe(tap(event => {
      if (s !== this.current) return;
      // Both progress and final responses contain the cumulative text, sometimes split mid-frame.
      const data = event.type === HttpEventType.DownloadProgress ? event.partialText
        : event.type === HttpEventType.Response ? event.body : null;
      if (!data) return;
      let end: number;
      while ((end = data.indexOf('\n', cursor)) !== -1) {
        const frame = JSON.parse(data.slice(cursor, end));
        cursor = end + 1;
        if (done || frame.error) throw new Error('Invalid narration stream');
        if (typeof frame.audio === 'string') {
          this.enqueue(s, batch, frame.audio);
          audio = true;
        } else if (typeof frame.text === 'string' && s.mode === 'EXPLAIN') {
          this.transcript.update(t => t + frame.text);
        } else if (frame.done === true && audio) {
          done = true;
        } else {
          throw new Error('Incomplete narration');
        }
      }
      if (event.type === HttpEventType.Response && cursor !== data.length) throw new Error('Truncated response');
    })).subscribe({
      complete: () => {
        if (s !== this.current) return;
        if (!done) return interrupted('The audio stream ended early.');
        s.fetching = false;
        batch.complete = true;
        this.drain(s);
      },
      error: (e: unknown) => {
        if (s !== this.current) return;
        const code = e instanceof HttpErrorResponse ? e.status : 0;
        if (code === 503) interrupted('OpenAI narration is not configured on this server.');
        else if (code === 403) interrupted('OpenAI narration requires administrator access to this book.');
        else if (code === 429) interrupted('Narration is busy. Please try again later.');
        else interrupted('OpenAI narration was interrupted or unavailable.');
      }
    });
  }

  private enqueue(s: Playback, batch: Batch, encoded: string): void {
    const bytes = atob(encoded);
    if (!bytes.length || bytes.length % 2 !== 0) throw new Error('Invalid PCM audio');
    const buffer = s.ctx.createBuffer(1, bytes.length / 2, 24000);
    const samples = buffer.getChannelData(0);
    const data = new DataView(Uint8Array.from(bytes, c => c.charCodeAt(0)).buffer);
    for (let i = 0; i < samples.length; i++) samples[i] = data.getInt16(i * 2, true) / 32768;
    const source = s.ctx.createBufferSource();
    source.buffer = buffer;
    source.connect(s.ctx.destination);
    source.onended = () => {
      if (this.current !== s) return;
      this.started(batch);
      if (--batch.pending === 0 && batch.complete) this.drain(s);
    };
    // Schedule adjacent PCM frames on the same clock, not one audio element per network delta.
    if (s.until <= s.ctx.currentTime) s.until = s.ctx.currentTime + 0.14;
    const rate = batch.chunk.rate ?? 1;
    if (rate !== 1) source.playbackRate.value = rate;
    source.start(s.until);
    if (batch.start === undefined) {
      batch.start = s.until;
      this.markAudible(s);
    }
    s.until += buffer.duration / rate;
    batch.pending++;
    if (this.status() !== 'paused') this.status.set('playing');
  }
}
