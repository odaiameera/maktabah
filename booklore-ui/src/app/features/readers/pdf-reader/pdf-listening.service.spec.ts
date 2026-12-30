import {TestBed} from '@angular/core/testing';
import {provideHttpClient} from '@angular/common/http';
import {HttpTestingController, provideHttpClientTesting} from '@angular/common/http/testing';
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest';
import {PdfListeningService} from './pdf-listening.service';
import {listeningPlan} from './pdf-listening-plan';
import {ReaderTtsService} from '../shared-study/reader-tts.service';
import {RealtimeNarrationService} from '../shared-study/realtime-narration.service';

describe('PDF listening on facing pages', () => {
  let player: PdfListeningService;
  const show = vi.fn();
  const read = vi.fn(async (page: number) => listeningPlan(['Top', 'Bottom'].map((s, i) =>
    ({text: `${s} ${page}.`, x: 10, y: i * 30, width: 120, height: 12}))));
  const spoken: SpeechSynthesisUtterance[] = [];
  function end() {
    const u = spoken.at(-1)!;
    u.onend?.call(u, {} as SpeechSynthesisEvent);
  }
  beforeEach(() => {
    spoken.length = 0;
    vi.stubGlobal('speechSynthesis', {cancel: vi.fn(), resume: vi.fn(), pause: vi.fn(), getVoices: () => [],
      speak: (u: SpeechSynthesisUtterance) => { spoken.push(u); u.onstart?.call(u, {} as SpeechSynthesisEvent); }});
    vi.stubGlobal('SpeechSynthesisUtterance', class {constructor(public text: string) {}});
    TestBed.configureTestingModule({providers: [PdfListeningService, provideHttpClient(), provideHttpClientTesting()]});
    player = TestBed.inject(PdfListeningService);
    player.attach({bookId: 9, pages: 14, read, show});
    player.offer(11);
  });
  afterEach(() => {
    player.stop();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
    vi.clearAllMocks();
  });

  it('prepares 12 after 11 without moving the audible bookmark early; browsing does not redirect audio', async () => {
    const play = vi.spyOn(TestBed.inject(RealtimeNarrationService), 'playSequence').mockImplementation(() => undefined);
    expect(read).not.toHaveBeenCalled();
    player.start('cloud');
    const [, next] = play.mock.calls[0];
    const first = await next(); first!.onStart!();
    expect(first?.text).toBe('Top 11.');
    const second = await next(); second!.onStart!();
    const right = await next();
    expect(right?.text).toBe('Top 12.');
    expect(player.cursor()).toMatchObject({page: 11, paragraph: 1});
    player.browse();
    right!.onStart!();
    expect(player.cursor()).toMatchObject({page: 12, paragraph: 0});
    expect(show).toHaveBeenLastCalledWith(12, false);
    player.follow();
    expect(show).toHaveBeenLastCalledWith(12, true, true);
    expect((await next())?.text).toBe('Bottom 12.');
    expect((await next())?.text).toBe('Top 13.');
  });

  it('supports independent paragraph and page controls and ignores cancelled completions', async () => {
    player.start('device');
    await vi.waitFor(() => expect(spoken.at(-1)?.text).toBe('Top 11.'));
    player.skip('page', 1);
    await vi.waitFor(() => expect(spoken.at(-1)?.text).toBe('Top 12.'));
    spoken[0].onend?.call(spoken[0], {} as SpeechSynthesisEvent);
    player.skip('paragraph', -1);
    await vi.waitFor(() => expect(spoken.at(-1)?.text).toBe('Bottom 11.'));
    player.skip('paragraph', 1);
    await vi.waitFor(() => expect(spoken.at(-1)?.text).toBe('Top 12.'));
    player.skip('page', -1);
    await vi.waitFor(() => expect(spoken.at(-1)?.text).toBe('Top 11.'));
    end();
    await vi.waitFor(() => expect(spoken.at(-1)?.text).toBe('Bottom 11.'));
    end();
    await vi.waitFor(() => expect(spoken.at(-1)?.text).toBe('Top 12.'));
    expect(spoken).toHaveLength(7);
  });

  it('never sends the next page when limited to this page', async () => {
    const play = vi.spyOn(TestBed.inject(RealtimeNarrationService), 'playSequence').mockImplementation(() => undefined);
    player.continuous.set(false);
    player.start('cloud');
    const [, next] = play.mock.calls[0];
    await next(); await next();
    expect(await next()).toBeNull();
    expect(read).not.toHaveBeenCalledWith(12);
  });

  it('does not send an explanation or overwrite the place solely on selecting text', async () => {
    player.start('device');
    await vi.waitFor(() => expect(spoken.at(-1)?.text).toBe('Top 11.'));
    const tts = TestBed.inject(ReaderTtsService);
    const play = vi.spyOn(tts.narration, 'play').mockImplementation(() => undefined);
    tts.offer(9, 'example()', 'selection');
    expect(play).not.toHaveBeenCalled();
    expect(player.paused()).toBe(true);
    tts.playCloud('EXPLAIN');
    expect(play).toHaveBeenCalledOnce();
    player.toggle();
    await vi.waitFor(() => expect(spoken).toHaveLength(2));
    expect(spoken.at(-1)?.text).toBe('Top 11.');
  });

  it('leaves the reading position on a blank page until the reader chooses to skip', async () => {
    read.mockResolvedValueOnce(listeningPlan([]));
    player.start('device');
    await vi.waitFor(() => expect(player.error()).toContain('page 11'));
    expect(spoken).toHaveLength(0);
    player.skip('page', 1);
    await vi.waitFor(() => expect(spoken[0]?.text).toBe('Top 12.'));
  });

  it('holds a new device position when a selection interrupts slow extraction', async () => {
    let finish!: (plan: ReturnType<typeof listeningPlan>) => void;
    read.mockImplementationOnce(() => new Promise(resolve => finish = resolve));
    player.start('device');
    player.stop();
    finish({paragraphs: [['Too late.']], fingerprint: 'aaaa1111'});
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(spoken).toHaveLength(0);
  });

  it('never advances a completed single-page reading on a later selection', async () => {
    const play = vi.spyOn(TestBed.inject(RealtimeNarrationService), 'playSequence').mockImplementation(() => undefined);
    player.continuous.set(false);
    player.start('cloud');
    const [, next, done] = play.mock.calls[0];
    (await next())!.onStart!();
    (await next())!.onStart!();
    done();
    TestBed.inject(ReaderTtsService).offer(9, 'example', 'selection');
    expect(player.sideTrip()).toBe(false);
    expect(player.visible()).toBe(false);
    expect(play).toHaveBeenCalledOnce();
  });

  it('never treats an unresolved paragraph count as the end of a page', async () => {
    player.start('device');
    expect(player.canSkip('paragraph', 1)).toBe(false);
    player.skip('paragraph', 1);
    await vi.waitFor(() => expect(spoken.at(-1)?.text).toBe('Top 11.'));
    expect(read).not.toHaveBeenCalledWith(12);
  });

  it('keeps the failed page as the retry target without repeating the previous paragraph', async () => {
    const play = vi.spyOn(TestBed.inject(RealtimeNarrationService), 'playSequence').mockImplementation(() => undefined);
    read.mockResolvedValueOnce({paragraphs: [['Start']], fingerprint: 'eeeeeeee'}).mockRejectedValueOnce(new Error('Load'));
    player.start('cloud');
    const [, next, done] = play.mock.calls[0];
    (await next())!.onStart!();
    expect(await next()).toBeNull();
    done();
    expect(player.cursor().page).toBe(12);
    expect(player.error()).toBeTruthy();
    player.toggle();
    expect((await play.mock.calls[1][1]())?.text).toBe('Top 12.');
  });

  it('retains the saved paragraph and part if the first extraction fails', async () => {
    const http = TestBed.inject(HttpTestingController);
    player.attach({userId: 7, fileId: 42, bookId: 9, pages: 14, read, show});
    http.expectOne(req => req.method === 'GET').flush({page: 12, paragraph: 1, part: 1,
      revision: 5, fingerprint: 'bbbbbbbb', finished: false});
    player.offer(11);
    const play = vi.spyOn(TestBed.inject(RealtimeNarrationService), 'playSequence').mockImplementation(() => undefined);
    read.mockRejectedValueOnce(new Error('Load')).mockResolvedValueOnce({
      paragraphs: [['Wrong'], ['Not this', 'Resume here']], fingerprint: 'bbbbbbbb'
    });
    player.start('cloud', true);
    const [, next, done] = play.mock.calls[0];
    expect(await next()).toBeNull();
    done();
    expect(player.error()).toBeTruthy();
    player.toggle();
    expect((await play.mock.calls[1][1]())?.text).toBe('Resume here');
  });

  it('retries the next device paragraph if synthesis fails before its first sound', async () => {
    player.start('device');
    await vi.waitFor(() => expect(spoken).toHaveLength(1));
    const tts = TestBed.inject(ReaderTtsService);
    vi.spyOn(tts, 'speakText').mockImplementationOnce((_text, _end, _start, fail) => fail?.());
    end();
    await vi.waitFor(() => expect(player.error()).toBeTruthy());
    player.toggle();
    await vi.waitFor(() => expect(spoken.at(-1)?.text).toBe('Bottom 11.'));
  });
});
