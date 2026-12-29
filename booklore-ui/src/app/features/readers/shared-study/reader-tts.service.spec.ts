import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest';
import {TestBed} from '@angular/core/testing';
import {ReaderTtsService} from './reader-tts.service';

describe('Reader speech playback', () => {
  const spoken: SpeechSynthesisUtterance[] = [];
  const synth = {
    paused: false,
    getVoices: () => [],
    pause() { this.paused = true; },
    resume() { this.paused = false; },
    cancel() { /* Web Speech cancellation clears the queue, not the pause flag. */ },
    speak(utterance: SpeechSynthesisUtterance) { spoken.push(utterance); }
  };
  let tts: ReaderTtsService;

  beforeEach(() => {
    spoken.length = 0;
    synth.paused = false;
    vi.stubGlobal('speechSynthesis', synth);
    vi.stubGlobal('SpeechSynthesisUtterance', class {
      constructor(public text: string) {}
    });
    tts = TestBed.inject(ReaderTtsService);
  });
  afterEach(() => { vi.unstubAllGlobals(); });

  it('unpauses the engine on skip and ignores completion of the old utterance', () => {
    tts.speakText('First. Second.');
    tts.togglePause();
    tts.nextSegment();
    spoken[0].onend?.call(spoken[0], {} as SpeechSynthesisEvent);
    expect(tts.state.currentSegment).toBe('Second.');
    expect(synth.paused).toBe(false);
    expect(tts.state.paused).toBe(false);
  });

  it('applies a new rate on resume, without speaking while paused', () => {
    tts.speakText('First.');
    tts.togglePause();
    tts.cycleRate();
    expect(spoken).toHaveLength(1);
    tts.togglePause();
    expect(spoken.at(-1)?.rate).toBe(1.25);
    expect(synth.paused).toBe(false);
  });

  it('preserves paragraph language boundaries and recognizes Arabic presentation forms', () => {
    tts.speakText('Heading\n\nﺳﻼﻡ');
    expect(spoken[0].text).toBe('Heading');
    expect(spoken[0].lang).toBe('en');
    tts.nextSegment();
    expect(spoken[1].lang).toBe('ar');
  });
});
