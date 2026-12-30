import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest';
import {TestBed} from '@angular/core/testing';
import {ReaderTtsService} from './reader-tts.service';
import {ReaderTtsBarComponent} from './reader-tts-bar.component';

describe('Reader speech playback', () => {
  const spoken: SpeechSynthesisUtterance[] = [];
  const synth = {
    paused: false,
    getVoices: (): SpeechSynthesisVoice[] => [],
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
  afterEach(() => {
    localStorage.removeItem('maktabah.tts.voice.en');
    localStorage.removeItem('maktabah.tts.voice.ar');
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  function voice(name: string, lang: string, localService = true): SpeechSynthesisVoice {
    return {name, lang, localService, default: false, voiceURI: `test:${name}`};
  }

  it('offers voices by language in the playback bar and labels online voices', () => {
    const enhanced = voice('Nora', 'en-IE', false);
    vi.spyOn(synth, 'getVoices').mockReturnValue([voice('Sam', 'en-US'), enhanced, voice('Layla', 'ar')]);
    const fixture = TestBed.createComponent(ReaderTtsBarComponent);
    tts.speakText('Listen to this.');
    fixture.detectChanges();
    const bar = fixture.nativeElement as HTMLElement;
    const menus = bar.querySelectorAll('select');
    expect(menus).toHaveLength(2);
    expect(menus[0].textContent).toContain('Nora');
    expect(menus[0].textContent).toContain('online');
    expect(menus[0].textContent).not.toContain('Layla');
    expect(menus[1].textContent).toContain('Layla');
    menus[0].value = enhanced.voiceURI;
    menus[0].dispatchEvent(new Event('change'));
    expect(spoken.at(-1)?.voice).toBe(enhanced);
  });

  it('prefers enhanced local narrators to the first vendor name, for both languages', () => {
    const basic = voice('Microsoft Basic', 'en-GB');
    const enhanced = voice('Serena (Enhanced)', 'en-GB');
    const natural = voice('Layla Natural', 'ar-JO');
    const online = voice('Online Neural', 'en-GB', false);
    vi.spyOn(synth, 'getVoices').mockReturnValue([basic, online, enhanced, voice('Apple Basic', 'ar'), natural]);
    tts.speakText('It was late. كان الوقت متأخراً.');
    expect(spoken[0].voice).toBe(enhanced);
    expect(spoken[0].lang).toBe('en-GB');
    tts.nextSegment();
    expect(spoken[1].voice).toBe(natural);
    expect(spoken[1].lang).toBe('ar-JO');
  });

  it('reads one wrapped PDF sentence continuously, then changes language at a paragraph break', () => {
    tts.speakText('The lamp in the\r\n  library was still\non.\n\nكان ضوءُ المكتبة\nلا يزال مُضاءً.');
    expect(spoken[0].text).toBe('The lamp in the library was still on.');
    expect(tts.state.totalSegments).toBe(2);
    spoken[0].onend?.call(spoken[0], {} as SpeechSynthesisEvent);
    expect(spoken[1].text).toBe('كان ضوءُ المكتبة لا يزال مُضاءً.');
    expect(spoken[1].lang).toBe('ar');
  });

  it('keeps unpunctuated language changes and list items separate from wrapped prose', () => {
    tts.speakText('Introduction\nمقدّمة\n• First item\n  with more text\n• Second item');
    const items = ['Introduction', 'مقدّمة', '• First item with more text', '• Second item'];
    for (const item of items) {
      expect(tts.state.currentSegment).toBe(item);
      tts.nextSegment();
    }
    expect(tts.state.active).toBe(false);
  });

  it('repairs split words without inserting spaces or stripping compound hyphens', () => {
    tts.speakText('The well-\nknown libra\u00ad\nrian opened the win\u00addow.');
    expect(spoken[0].text).toBe('The well-known librarian opened the window.');
  });

  it('keeps titles, decimals and Arabic clause pauses inside their sentences', () => {
    tts.speakText('Dr.\nMalik measured 3.14 metres.\nهل رأيتَ ذلك؟ نعم؛ كان واضحاً.');
    expect(spoken[0].text).toBe('Dr. Malik measured 3.14 metres.');
    tts.nextSegment();
    expect(spoken[1].text).toBe('هل رأيتَ ذلك؟');
    tts.nextSegment();
    expect(spoken[2].text).toBe('نعم؛ كان واضحاً.');
  });

  it('prefers a clause break to an arbitrary word limit in long sentences', () => {
    const clause = 'We followed the winding river '.repeat(5).trim() + ',';
    const rest = 'then we followed a trail into the forest '.repeat(4).trim() + '.';
    tts.speakText(`${clause} ${rest}`);
    expect(spoken[0].text).toBe(clause);
    tts.nextSegment();
    expect(spoken[1].text).toBe(rest);
  });

  it('lets the reader change voice per language and remembers it without unpausing', () => {
    const voices = [voice('David Enhanced', 'en-US'), voice('Sean', 'en-IE'), voice('Salma', 'ar-EG')];
    vi.spyOn(synth, 'getVoices').mockReturnValue(voices);
    tts.speakText('The lamp glowed. كان المصباح مضيئًا.');
    tts.togglePause();
    tts.setVoice('en', voices[1].voiceURI);
    expect(spoken).toHaveLength(1);
    expect(tts.state.paused).toBe(true);
    tts.togglePause();
    expect(spoken[1].voice).toBe(voices[1]);
    tts.nextSegment();
    expect(spoken[2].voice).toBe(voices[2]);
    tts.setVoice('en', voices[0].voiceURI);
    expect(spoken).toHaveLength(3);
    tts.setVoice('en', voices[1].voiceURI);
    tts.stop();
    TestBed.resetTestingModule();
    tts = TestBed.inject(ReaderTtsService);
    tts.speakText('Still here.');
    expect(spoken.at(-1)?.voice).toBe(voices[1]);
    tts.setVoice('en', '');
    expect(spoken.at(-1)?.voice).toBe(voices[0]);
  });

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

  it('offers a choice without spending credits and retains the device voice and page callback', () => {
    const fixture = TestBed.createComponent(ReaderTtsBarComponent);
    const play = vi.spyOn(tts.narration, 'play').mockImplementation(() => undefined);
    const next = vi.fn();
    tts.offer(9, 'First line\nwraps here.', 'page', next);
    fixture.detectChanges();
    const buttons = Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('button'));
    expect(buttons.some(b => b.textContent?.includes('Read with OpenAI'))).toBe(true);
    expect(spoken).toHaveLength(0);
    buttons.find(b => b.textContent?.includes('Device voice'))!.click();
    expect(spoken[0].text).toBe('First line wraps here.');
    expect(play).not.toHaveBeenCalled();
    tts.nextSegment();
    expect(next).toHaveBeenCalledOnce();
  });

  it('preserves selected code in both modes and never explains automatically', () => {
    const play = vi.spyOn(tts.narration, 'play').mockImplementation(() => undefined);
    const code = 'for i in range(3):\n    print(i)';
    tts.offer(9, code, 'selection');
    expect(play).not.toHaveBeenCalled();
    tts.playCloud('READ');
    expect(play).toHaveBeenCalledExactlyOnceWith(9, 'READ', [code]);
    tts.playCloud('EXPLAIN');
    expect(play).toHaveBeenLastCalledWith(9, 'EXPLAIN', [code]);
    tts.stop();
    expect(tts.passage()).toBeNull();
  });

  it('groups wrapped prose into bounded multi-sentence requests, not one request per line', () => {
    const play = vi.spyOn(tts.narration, 'play').mockImplementation(() => undefined);
    const text = 'A lamp in the\nlibrary. Another sentence. '.repeat(65).trim();
    tts.offer(9, text, 'section');
    tts.playCloud('READ');
    const chunks = play.mock.calls[0][2];
    expect(chunks.length).toBeGreaterThan(1);
    expect(chunks.every(part => part.length <= 1000)).toBe(true);
    expect(chunks.join(' ')).toBe(text.replace(/\n/g, ' '));
  });
});
