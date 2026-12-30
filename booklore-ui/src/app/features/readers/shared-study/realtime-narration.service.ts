import {HttpClient, HttpErrorResponse, HttpEventType} from '@angular/common/http';
import {DestroyRef, Injectable, inject, signal} from '@angular/core';
import {Subscription, tap} from 'rxjs';
import {API_CONFIG} from '../../../core/config/api-config';

export type NarrationMode = 'READ' | 'EXPLAIN';
type PlaybackState = 'idle' | 'loading' | 'playing' | 'paused' | 'ended' | 'error';
interface Playback {
  ctx: AudioContext;
  bookId: number;
  mode: NarrationMode;
  parts: string[];
  index: number;
  until: number;
  pending: number;
  fetching: boolean;
  request?: Subscription;
  timer?: ReturnType<typeof setTimeout>;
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
    if (!this.http || typeof AudioContext === 'undefined') {
      this.fail('Streaming audio is unavailable in this browser.');
      return;
    }
    try {
      // Unlock sound on the user gesture, before submitting any paid request.
      const s: Playback = {ctx: new AudioContext(), bookId, mode, parts, index: 0, until: 0, pending: 0, fetching: false};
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
      this.status.set(s.pending ? 'playing' : 'loading');
      this.resume(s);
    } else {
      this.status.set('paused');
      clearTimeout(s.timer);
      s.ctx.suspend().catch(() => {
        if (s === this.current) this.fail('Could not pause playback.');
      });
    }
  }

  private resume(s: Playback): void {
    s.ctx.resume().then(() => this.pump(s)).catch(() => {
      if (s === this.current) this.fail('Your browser blocked audio playback.');
    });
  }

  private release(): void {
    const s = this.current;
    this.current = undefined;
    if (!s) return;
    clearTimeout(s.timer);
    s.request?.unsubscribe();
    void s.ctx.close().catch(() => undefined);
  }

  private fail(message: string): void {
    this.release();
    this.status.set('error');
    this.error.set(message);
  }

  private pump(s: Playback): void {
    if (s !== this.current || s.fetching || this.status() === 'paused' || !this.http) return;
    clearTimeout(s.timer);
    if (s.index >= s.parts.length) {
      if (!s.pending) {
        this.release();
        this.status.set('ended');
      }
      return;
    }
    // Stay at most one passage ahead. Suspending the audio clock also suspends further requests.
    const wait = s.until - s.ctx.currentTime - 8;
    if (wait > 0) {
      s.timer = setTimeout(() => this.pump(s), wait * 1000);
      return;
    }
    const body = {mode: s.mode, text: s.parts[s.index++]};
    s.fetching = true;
    if (!s.pending) this.status.set('loading');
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
          this.enqueue(s, frame.audio);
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
        if (!done) return this.fail('The audio stream ended early.');
        s.fetching = false;
        this.pump(s);
      },
      error: (e: unknown) => {
        if (s !== this.current) return;
        const code = e instanceof HttpErrorResponse ? e.status : 0;
        if (code === 503) this.fail('OpenAI narration is not configured on this server.');
        else if (code === 403) this.fail('OpenAI narration requires administrator access to this book.');
        else if (code === 429) this.fail('Narration is busy. Please try again later.');
        else this.fail('OpenAI narration was interrupted or unavailable.');
      }
    });
  }

  private enqueue(s: Playback, encoded: string): void {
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
      if (--s.pending === 0) this.pump(s);
    };
    // Schedule adjacent PCM frames on the same clock, not one audio element per network delta.
    if (s.until <= s.ctx.currentTime) s.until = s.ctx.currentTime + 0.14;
    source.start(s.until);
    s.until += buffer.duration;
    s.pending++;
    if (this.status() !== 'paused') this.status.set('playing');
  }
}
