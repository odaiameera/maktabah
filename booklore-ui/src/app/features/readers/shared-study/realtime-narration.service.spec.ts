import {TestBed} from '@angular/core/testing';
import {provideHttpClient, HttpEventType} from '@angular/common/http';
import {HttpTestingController, provideHttpClientTesting} from '@angular/common/http/testing';
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest';
import {API_CONFIG} from '../../../core/config/api-config';
import {RealtimeNarrationService} from './realtime-narration.service';

// Unit tests replace only the network and the audio hardware.
class AudioDevice {
  static current: AudioDevice;
  currentTime = 0;
  destination = {};
  resume = vi.fn(async () => undefined);
  suspend = vi.fn(async () => undefined);
  close = vi.fn(async () => undefined);
  samples: number[] = [];
  sources: {start: ReturnType<typeof vi.fn>; onended?: () => void}[] = [];
  constructor() { AudioDevice.current = this; }
  createBuffer(_channels: number, length: number, rate: number) {
    const data = new Float32Array(length);
    return {duration: length / rate, getChannelData: () => data, data};
  }
  createBufferSource() {
    const source = {buffer: null as {data: Float32Array} | null, connect: vi.fn(), start: vi.fn(() => {
      this.samples.push(...(source.buffer?.data ?? []));
    })};
    this.sources.push(source);
    return source;
  }
}

describe('OpenAI narration', () => {
  const url = `${API_CONFIG.BASE_URL}/api/v1/study/books/9/narration`;
  const audio = '{"audio":"AID/fw=="}\n'; // PCM16: -32768 and 32767
  const done = '{"done":true}\n';
  let http: HttpTestingController;
  let player: RealtimeNarrationService;
  beforeEach(() => {
    TestBed.configureTestingModule({providers: [provideHttpClient(), provideHttpClientTesting()]});
    vi.stubGlobal('AudioContext', AudioDevice);
    http = TestBed.inject(HttpTestingController);
    player = TestBed.inject(RealtimeNarrationService);
  });
  afterEach(() => {
    player?.stop();
    http?.verify();
    vi.unstubAllGlobals();
  });

  it('streams PCM before the request finishes without duplicating partial lines', async () => {
    player.play(9, 'READ', ['Hello there.']);
    await Promise.resolve();
    const req = http.expectOne(url);
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({mode: 'READ', text: 'Hello there.'});
    const ctx = AudioDevice.current;
    req.event({type: HttpEventType.DownloadProgress, loaded: 2, partialText: audio.slice(0, 2)});
    expect(ctx.sources).toHaveLength(0);
    req.event({type: HttpEventType.DownloadProgress, loaded: audio.length, partialText: audio});
    expect(ctx.samples).toEqual([-1, 32767 / 32768]);
    req.flush(audio + done);
    expect(ctx.sources).toHaveLength(1);
    expect(player.status()).toBe('playing');
    ctx.sources[0].onended?.();
    expect(player.status()).toBe('ended');
  });

  it('does not mark queued PDF paragraphs as heard or spend beyond one ahead', async () => {
    const started: number[] = [];
    const finished = vi.fn();
    let next = 0;
    const read = async () => {
      const n = ++next;
      return n <= 3 ? {text: `Paragraph ${n}`, onStart: () => started.push(n)} : null;
    };
    player.playSequence(9, read, finished);
    await vi.waitFor(() => expect(next).toBe(1));
    http.expectOne(url).flush(audio + done);
    await vi.waitFor(() => expect(next).toBe(2));
    http.expectOne(url).flush(audio + done);
    await Promise.resolve();
    expect(next).toBe(2);
    expect(started).toEqual([]);
    const ctx = AudioDevice.current;
    ctx.sources[0].onended?.();
    expect(started).toEqual([1]);
    await vi.waitFor(() => expect(next).toBe(3));
    http.expectOne(url).flush(audio + done);
    ctx.sources[1].onended?.();
    expect(started).toEqual([1, 2]);
    expect(finished).not.toHaveBeenCalled();
    ctx.sources[2].onended?.();
    await vi.waitFor(() => expect(finished).toHaveBeenCalledOnce());
    expect(started).toEqual([1, 2, 3]);
    expect(player.status()).toBe('ended');
  });

  it('ignores a page that resolves after Stop', async () => {
    let resolve!: (p: {text: string; onStart: () => void}) => void;
    const page = new Promise<{text: string; onStart: () => void}>(r => resolve = r);
    player.playSequence(9, () => page, vi.fn());
    await Promise.resolve();
    player.stop();
    resolve({text: 'Stale', onStart: vi.fn()});
    await Promise.resolve();
    http.expectNone(url);
  });

  it('only explains on request and keeps Python indentation and Unicode in the stream', async () => {
    const code = 'for i in range(3):\n    print(i)';
    player.play(9, 'EXPLAIN', [code]);
    await Promise.resolve();
    const req = http.expectOne(url);
    expect(req.request.body).toEqual({mode: 'EXPLAIN', text: code});
    const text = '{"text":"ثلاث مرّات"}\n';
    req.event({type: HttpEventType.DownloadProgress, loaded: text.length, partialText: text});
    req.flush(text + audio + done);
    expect(player.transcript()).toBe('ثلاث مرّات');
    player.stop();
    expect(player.transcript()).toBe('');
  });

  it('pauses without reissuing a paid request, queues the next passage only on resume', async () => {
    player.play(9, 'READ', ['first', 'second']);
    await Promise.resolve();
    const first = http.expectOne(url);
    first.event({type: HttpEventType.DownloadProgress, loaded: audio.length, partialText: audio});
    player.togglePause();
    first.flush(audio + done);
    expect(player.status()).toBe('paused');
    http.expectNone(url);
    player.togglePause();
    await Promise.resolve();
    const second = http.expectOne(url);
    expect(second.request.body.text).toBe('second');
    expect(AudioDevice.current.suspend).toHaveBeenCalledOnce();
    player.stop();
    expect(second.cancelled).toBe(true);
    expect(AudioDevice.current.close).toHaveBeenCalledOnce();
    AudioDevice.current.sources[0].onended?.();
    expect(player.status()).toBe('idle');
  });

  it('stopping immediately prevents even the initial request', async () => {
    player.play(9, 'READ', ['wait']);
    player.stop();
    await Promise.resolve();
    http.expectNone(url);
  });

  it.each([audio, done, '{"error":true}\n', '{"audio":"Ag=="}\n' + done, 'not JSON\n'])(
    'rejects malformed or incomplete responses and does not retry: %s', async data => {
      player.play(9, 'READ', ['first', 'second']);
      await Promise.resolve();
      http.expectOne(url).flush(data);
      expect(player.status()).toBe('error');
      expect(AudioDevice.current.close).toHaveBeenCalledOnce();
      http.expectNone(url);
    });

  it('gives a useful fallback instead of retrying a missing server key', async () => {
    player.play(9, 'READ', ['one']);
    await Promise.resolve();
    http.expectOne(url).flush('not available', {status: 503, statusText: 'Not configured'});
    expect(player.error()).toContain('not configured');
    http.expectNone(url);
  });

  it('finishes the audible paragraph before reporting a failed lookahead', async () => {
    const began = vi.fn();
    let i = 0;
    player.playSequence(9, async () => ({text: String(++i), onStart: began}), vi.fn());
    await vi.waitFor(() => expect(i).toBe(1));
    http.expectOne(url).flush(audio + done);
    await vi.waitFor(() => expect(i).toBe(2));
    http.expectOne(url).flush('', {status: 429, statusText: 'Busy'});
    expect(player.status()).toBe('playing');
    expect(began).not.toHaveBeenCalled();
    AudioDevice.current.sources[0].onended?.();
    expect(began).toHaveBeenCalledOnce();
    expect(player.status()).toBe('error');
    expect(player.error()).toContain('busy');
  });
});
