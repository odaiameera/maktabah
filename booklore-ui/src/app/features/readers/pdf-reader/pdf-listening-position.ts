import {HttpClient} from '@angular/common/http';
import {signal} from '@angular/core';
import {Subscription} from 'rxjs';
import {API_CONFIG} from '../../../core/config/api-config';

export interface ListeningMark {
  page: number;
  paragraph: number;
  part: number;
  fingerprint: string;
  finished: boolean;
}

type Stored = ListeningMark & {revision: number};

function sameMark(a: ListeningMark, b: ListeningMark): boolean {
  return a.page === b.page && a.paragraph === b.paragraph && a.part === b.part
    && a.fingerprint === b.fingerprint && a.finished === b.finished;
}

function valid(p: Stored | null): p is Stored {
  return !!p && [p.page, p.paragraph, p.part, p.revision].every(n => Number.isSafeInteger(n) && n >= 0)
    && p.page > 0 && typeof p.finished === 'boolean' && /^[a-f0-9]{8}$/.test(p.fingerprint);
}

/** One owner + PDF file. Audio and book text never enter the cache or the sync payload. */
export class PdfListeningPosition {
  readonly saved = signal<ListeningMark | null>(null);
  readonly warning = signal('');
  private readonly key: string;
  private readonly url: string;
  private revision = 0;
  private loading = true;
  private writing = false;
  private dirty = false;
  private conflict = false;
  private inFlight: Stored | null = null;
  private readonly predecessors: Stored[] = [];
  private readonly subscriptions = new Subscription();

  constructor(private readonly http: HttpClient, private readonly user: number, book: number, file: number) {
    this.key = `maktabah.listen.v1.${user}.${book}.${file}`;
    this.url = `${API_CONFIG.BASE_URL}/api/v1/study/books/${book}/files/${file}/listening-position`;
    try {
      const cached = JSON.parse(localStorage.getItem(this.key) ?? 'null');
      if (valid(cached?.mark)) {
        this.revision = cached.mark.revision;
        this.saved.set(cached.mark);
        this.dirty = cached.dirty === true;
        if (this.dirty) {
          if (Array.isArray(cached.predecessors)) {
            for (const previous of cached.predecessors) this.remember(previous);
          }
          this.remember(cached.predecessor);
          this.remember(cached.inFlight);
        }
      }
    } catch { /* Storage is optional. */ }
    const initial = this.saved();
    this.subscriptions.add(this.http.get<Stored | null>(this.url, {timeout: 8000, params: {viewer: user}}).subscribe({
      next: remote => {
        this.loading = false;
        if (remote !== null && !valid(remote)) return this.offline();
        if (remote && remote.revision > this.revision) {
          const acknowledged = this.acknowledgesPredecessor(remote);
          this.inFlight = null;
          this.predecessors.length = 0;
          this.revision = remote.revision;
          // Preserve a newer local mark only when the server committed our preceding PUT.
          // A fresh mark made during this GET also supersedes the initial bookmark.
          if (initial === this.saved() && !(acknowledged && initial && !sameMark(initial, remote))) {
            this.saved.set(remote);
            this.dirty = false;
          }
          this.cache();
        } else if (!remote && !this.dirty) {
          this.revision = 0;
          this.saved.set(null);
          this.cache();
        }
        this.flush();
      },
      error: () => { this.loading = false; this.offline(); }
    }));
  }

  private remember(mark: Stored | null): void {
    if (valid(mark) && mark.revision === this.revision && !this.predecessors.some(p => sameMark(p, mark))) {
      this.predecessors.push(mark);
    }
  }

  private acknowledgesPredecessor(remote: Stored): boolean {
    return remote.revision === this.revision + 1
      && this.predecessors.some(p => p.revision === this.revision && sameMark(remote, p));
  }

  detach(): void {
    this.subscriptions.unsubscribe();
  }

  save(p: ListeningMark): void {
    if (this.subscriptions.closed) return;
    const {page, paragraph, part, fingerprint, finished} = p;
    this.saved.set({page, paragraph, part, fingerprint, finished});
    this.dirty = true;
    this.cache();
    this.flush();
  }

  flush(): void {
    const p = this.saved();
    if (this.subscriptions.closed || !p || !this.dirty || this.writing || this.loading || this.conflict) return;
    this.writing = true;
    this.remember(this.inFlight);
    this.inFlight = {...p, revision: this.revision};
    this.cache();
    this.subscriptions.add(this.http.put<void>(this.url, this.inFlight, {timeout: 8000, params: {viewer: this.user}}).subscribe({
      next: () => {
        this.writing = false;
        this.inFlight = null;
        this.predecessors.length = 0;
        this.warning.set('');
        this.revision++;
        this.dirty = this.saved() !== p;
        this.cache();
        this.flush();
      },
      error: err => {
        if (err.status !== 409) {
          this.writing = false;
          return this.offline();
        }
        // The rejected PUT cannot have committed. Only earlier uncertain writes qualify.
        this.inFlight = null;
        this.cache();
        if (!this.predecessors.length) return this.reportConflict();
        this.subscriptions.add(this.http.get<Stored | null>(this.url, {timeout: 8000, params: {viewer: this.user}}).subscribe({
          next: remote => {
            if (!valid(remote) || !this.acknowledgesPredecessor(remote)) {
              return this.reportConflict();
            }
            this.revision = remote.revision;
            this.predecessors.length = 0;
            this.writing = false;
            // A new paragraph may have started while an identical recovery PUT was pending.
            const latest = this.saved();
            this.dirty = !!latest && !sameMark(latest, remote);
            this.warning.set('');
            this.cache();
            this.flush();
          },
          error: () => this.reportConflict()
        }));
      }
    }));
  }

  private reportConflict(): void {
    this.writing = false;
    this.conflict = true;
    this.warning.set('A newer position exists on another device. Reopen the book to sync.');
  }

  private offline(): void {
    this.warning.set('Listening position could not sync.');
  }

  private cache(): void {
    if (this.conflict) return;
    try {
      const p = this.saved();
      if (!p) localStorage.removeItem(this.key);
      else localStorage.setItem(this.key, JSON.stringify({
        mark: {...p, revision: this.revision}, dirty: this.dirty,
        inFlight: this.inFlight, predecessors: this.predecessors
      }));
    } catch { /* Server saves still work when local storage is unavailable. */ }
  }
}
