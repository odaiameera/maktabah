import {HttpClient} from '@angular/common/http';
import {computed, inject, Injectable, signal} from '@angular/core';
import {takeUntilDestroyed} from '@angular/core/rxjs-interop';
import {ReaderTtsService} from '../shared-study/reader-tts.service';
import {NarrationChunk, RealtimeNarrationService} from '../shared-study/realtime-narration.service';
import {ListeningPlan} from './pdf-listening-plan';
import {ListeningMark, PdfListeningPosition} from './pdf-listening-position';

interface PdfSource {
  bookId: number;
  userId?: number;
  fileId?: number;
  pages: number;
  read: (page: number) => Promise<ListeningPlan>;
  show: (page: number | null, follow: boolean, explicit?: boolean) => void;
}

type Engine = 'device' | 'cloud';
type Cursor = Pick<ListeningMark, 'page' | 'paragraph' | 'part'>;
const atPage = (page: number): Cursor => ({page, paragraph: 0, part: 0});

/** Scoped to one PDF reader. Page numbers are one-based; paragraph and request offsets are zero-based. */
@Injectable()
export class PdfListeningService {
  private readonly http = inject(HttpClient);
  readonly tts = inject(ReaderTtsService);
  // The host provides a separate audio context for the book. A selection uses the root TTS context.
  readonly cloud = inject(RealtimeNarrationService);
  private source?: PdfSource;
  private generation = 0;
  private retry?: {target: Cursor; fingerprint?: string};
  private readonly plans = new Map<number, Promise<ListeningPlan>>();
  private readonly position = signal<PdfListeningPosition | null>(null);
  private readonly problem = signal('');
  private readonly onHold = signal(false);
  readonly paused = this.onHold.asReadonly();
  readonly engine = signal<Engine | null>(null);
  readonly visible = signal(false);
  readonly cursor = signal<Cursor>(atPage(1));
  readonly count = signal(0);
  readonly continuous = signal(true);
  readonly following = signal(true);
  readonly ended = signal(false);
  readonly sideTrip = signal(false);
  readonly rate = signal(1);
  readonly saved = computed(() => this.position()?.saved() ?? null);
  readonly warning = computed(() => this.position()?.warning() ?? '');
  readonly error = computed(() => this.problem() || (this.engine() === 'cloud' ? this.cloud.error() : ''));
  readonly playing = computed(() => !!this.engine() && !this.onHold() && !this.ended() && !this.error());

  constructor() {
    this.tts.beforeSelection.pipe(takeUntilDestroyed()).subscribe(bookId => {
      if (!this.visible() || bookId !== this.source?.bookId) return;
      if (!this.engine() || this.ended() || this.error()) return this.stop();
      if (this.playing()) this.toggle();
      this.sideTrip.set(true);
      // Web Speech has a single global queue, unlike the independent OpenAI contexts.
      if (this.engine() === 'device') this.generation++;
    });
  }

  detach(): void {
    this.position()?.detach();
    this.position.set(null);
    this.stop();
    this.source = undefined;
    this.plans.clear();
  }

  attach(source: PdfSource): void {
    this.detach();
    this.source = source;
    this.position.set(source.userId && source.fileId
      ? new PdfListeningPosition(this.http, source.userId, source.bookId, source.fileId) : null);
  }

  offer(page: number): void {
    if (!this.validPage(page)) return;
    this.stop();
    this.cursor.set(atPage(page));
    this.visible.set(true);
  }

  get pages(): number { return this.source?.pages ?? 0; }

  private validPage(page: number): boolean {
    return Number.isInteger(page) && page >= 1 && page <= this.pages;
  }

  useDevice(): void {
    if (!this.tts.state.supported) return;
    this.engine.set('device');
    this.resumeCursor();
  }

  private resumeCursor(): void {
    this.playFrom(this.retry?.target ?? this.cursor(), false, this.retry?.fingerprint);
  }

  start(engine: Engine, resume = false, page = this.cursor().page): void {
    const mark = resume ? this.saved() : null;
    if (!this.validPage(mark?.page ?? page)) return;
    this.engine.set(engine);
    this.following.set(true);
    this.playFrom(mark ?? atPage(page), false, mark?.fingerprint);
  }

  browse(): void { this.following.set(false); }

  follow(): void {
    this.following.set(true);
    this.source?.show(this.cursor().page, true, true);
  }

  canSkip(unit: 'page' | 'paragraph', by: -1 | 1): boolean {
    const c = this.cursor();
    if (!this.validPage(c.page)) return false;
    if (unit === 'paragraph') {
      const count = this.count();
      if (!count || c.paragraph < 0 || c.paragraph >= count) return false;
      if (c.paragraph + by >= 0 && c.paragraph + by < count) return true;
    }
    return this.validPage(c.page + by);
  }

  skip(unit: 'page' | 'paragraph', by: -1 | 1): void {
    if (!this.canSkip(unit, by)) return;
    const c = this.cursor();
    const n = c.paragraph + by;
    const within = unit === 'paragraph' && n >= 0 && n < this.count();
    const target = within ? {...c, paragraph: n, part: 0} : atPage(c.page + by);
    if (!within && unit === 'paragraph' && by < 0) target.paragraph = -1;
    this.seek(target);
  }

  readHere(page: number): void {
    this.seek(atPage(page));
  }

  private seek(target: Cursor): void {
    if (!this.validPage(target.page)) return;
    this.following.set(true);
    this.playFrom(target, this.onHold());
  }

  toggle(): void {
    const target = this.cursor();
    if (this.sideTrip()) {
      this.tts.stop();
      this.sideTrip.set(false);
      this.follow();
    }
    if (this.error() || this.ended()) {
      const page = target.page < this.pages ? target.page + 1 : 1;
      if (this.ended()) this.playFrom(atPage(page));
      else this.resumeCursor();
      return;
    }
    const hold = !this.onHold();
    this.onHold.set(hold);
    if (hold) this.flush();
    if (this.engine() === 'cloud' && this.cloud.status() !== 'idle') {
      this.cloud.togglePause();
    } else if (this.engine() === 'device' && this.tts.state.active) {
      this.tts.togglePause();
    } else if (hold) {
      this.generation++;
    } else {
      this.resumeCursor();
    }
  }

  flush(): void { this.position()?.flush(); }

  stop(): void {
    this.generation++;
    this.retry = undefined;
    this.flush();
    this.cloud.stop();
    this.tts.stop();
    this.source?.show(null, false);
    this.visible.set(false);
    this.engine.set(null);
    this.onHold.set(false);
    this.sideTrip.set(false);
    this.problem.set('');
    this.ended.set(false);
    this.count.set(0);
  }

  private plan(page: number): Promise<ListeningPlan> {
    let entry = this.plans.get(page);
    if (!entry) {
      const request = this.source!.read(page);
      entry = request.catch(error => {
        if (this.plans.get(page) === entry) this.plans.delete(page);
        throw error;
      });
      this.plans.set(page, entry);
      if (this.plans.size > 3) this.plans.delete(this.plans.keys().next().value!);
    }
    return entry;
  }

  private playFrom(start: Cursor, hold = false, fingerprint?: string): void {
    const source = this.source;
    if (!source || !this.engine() || !this.validPage(start.page)) return;
    const id = ++this.generation;
    this.retry = {target: start, fingerprint};
    this.cloud.stop();
    this.tts.stop();
    this.sideTrip.set(false);
    this.onHold.set(hold);
    this.ended.set(false);
    this.problem.set('');
    if (this.cursor().page !== start.page) this.count.set(0);
    this.cursor.set({...start, paragraph: Math.max(0, start.paragraph)});
    let request: Cursor | null = start;
    let blocked: Cursor | null = null;
    let loadFailed = false;
    let last: ListeningMark | null = null;
    let initial = true;
    const next = async (): Promise<NarrationChunk | null> => {
      if (!request || id !== this.generation) return null;
      const page = request.page;
      let plan: ListeningPlan;
      try {
        plan = await this.plan(page);
      } catch {
        if (id !== this.generation) return null;
        blocked = request;
        loadFailed = true;
        return null;
      }
      if (id !== this.generation) return null;
      const paragraphs = plan.paragraphs;
      if (!paragraphs.length) {
        blocked = request;
        return null;
      }
      let {paragraph, part} = request;
      if (paragraph < 0) paragraph = paragraphs.length - 1;
      if ((fingerprint && fingerprint !== plan.fingerprint) || !paragraphs[paragraph]?.[part]) {
        paragraph = part = 0;
      }
      fingerprint = undefined;
      this.retry = undefined;
      const here = {page, paragraph, part};
      const parts = paragraphs[paragraph];
      request = part + 1 < parts.length ? {...here, part: part + 1}
        : paragraph + 1 < paragraphs.length ? {page, paragraph: paragraph + 1, part: 0}
        : this.continuous() && page < source.pages ? atPage(page + 1) : null;
      const display = () => {
        this.cursor.set(here);
        this.count.set(paragraphs.length);
        source.show(page, this.following());
      };
      if (initial) display();
      initial = false;
      return {text: parts[part], rate: this.rate(), onFailure: display, onStart: () => {
        if (id !== this.generation) return;
        if (last) display();
        last = {...here, fingerprint: plan.fingerprint, finished: false};
        this.position()?.save(last);
      }};
    };
    const finish = () => {
      if (id !== this.generation) return;
      if (blocked) {
        this.retry = {target: blocked, fingerprint};
        const {page, paragraph, part} = blocked;
        this.cursor.set({page, paragraph: Math.max(0, paragraph), part});
        this.count.set(0);
        source.show(blocked.page, this.following());
        this.problem.set(loadFailed
          ? `Could not load page ${blocked.page}. Retry or choose another page.`
          : `No selectable text on page ${blocked.page}. Choose another page.`);
      } else {
        this.ended.set(true);
        if (last) this.position()?.save(last.page === source.pages ? {...last, finished: true}
          : {...atPage(last.page + 1), fingerprint: '00000000', finished: false});
      }
    };
    const failed = () => {
      if (id === this.generation) this.problem.set('Reading interrupted. Retry or choose another page.');
    };
    if (hold) {
      void next().then(unit => { if (!unit) finish(); }).catch(failed);
    } else if (this.engine() === 'cloud') {
      this.cloud.playSequence(source.bookId, next, finish);
    } else {
      const speak = () => {
        void next().then(unit => {
          if (id !== this.generation) return;
          if (!unit) return finish();
          this.tts.speakText(unit.text, speak, unit.onStart, () => {
            if (id !== this.generation) return;
            unit.onFailure?.();
            failed();
          });
        }).catch(failed);
      };
      speak();
    }
  }
}
