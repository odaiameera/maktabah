import {Component, ElementRef, HostListener, inject, OnDestroy, OnInit, ViewChild} from '@angular/core';
import {BehaviorSubject, combineLatest, of, Subscription} from 'rxjs';
import {catchError, debounceTime, distinctUntilChanged, map, switchMap, tap} from 'rxjs/operators';
import {Book} from '../../model/book.model';
import {FormsModule} from '@angular/forms';
import {InputTextModule} from 'primeng/inputtext';
import {BookService} from '../../service/book.service';
import {Button} from 'primeng/button';
import {SlicePipe} from '@angular/common';
import {Skeleton} from 'primeng/skeleton';
import {UrlHelperService} from '../../../../shared/service/url-helper.service';
import {Router} from '@angular/router';
import {IconField} from 'primeng/iconfield';
import {InputIcon} from 'primeng/inputicon';
import {HeaderFilter} from '../book-browser/filters/HeaderFilter';
import {TranslocoDirective, TranslocoService} from '@jsverse/transloco';
import {DomSanitizer, SafeHtml} from '@angular/platform-browser';
import DOMPurify from 'dompurify';
import {
  BookSearchHit,
  NoteSearchHit,
  PassageSearchHit,
  SearchMode,
  UnifiedSearchService
} from '../../../../shared/service/unified-search.service';

export type SearchNavItem =
  | { kind: 'book'; hit: BookSearchHit }
  | { kind: 'fallbackBook'; book: Book }
  | { kind: 'passage'; hit: PassageSearchHit }
  | { kind: 'note'; hit: NoteSearchHit };

@Component({
  selector: 'app-book-searcher',
  templateUrl: './book-searcher.component.html',
  imports: [
    FormsModule,
    InputTextModule,
    Button,
    SlicePipe,
    Skeleton,
    IconField,
    InputIcon,
    TranslocoDirective,
  ],
  styleUrls: ['./book-searcher.component.scss'],
  standalone: true
})
export class BookSearcherComponent implements OnInit, OnDestroy {
  @ViewChild('searchInputEl') searchInputEl?: ElementRef<HTMLInputElement>;

  searchQuery = '';
  searchMode: SearchMode = 'LEXICAL';
  effectiveMode: SearchMode = 'LEXICAL';
  hybridAvailable = true;
  usingUnifiedBackend = false;
  processingTimeMs = 0;

  bookHits: BookSearchHit[] = [];
  passageHits: PassageSearchHit[] = [];
  noteHits: NoteSearchHit[] = [];
  books: Book[] = []; // Local fallback catalog books when Meilisearch is offline/disabled
  navItems: SearchNavItem[] = [];

  isLoading = false;
  activeIndex = -1;
  isSearchFocused = false;

  #querySubject = new BehaviorSubject<string>('');
  #modeSubject = new BehaviorSubject<SearchMode>('LEXICAL');
  #subscription!: Subscription;

  private bookService = inject(BookService);
  private unifiedSearchService = inject(UnifiedSearchService);
  private router = inject(Router);
  protected urlHelper = inject(UrlHelperService);
  private readonly t = inject(TranslocoService);
  private elRef = inject(ElementRef);
  private sanitizer = inject(DomSanitizer);

  ngOnInit(): void {
    const debouncedQuery$ = this.#querySubject.pipe(
      map(q => q.trim()),
      debounceTime(180),
      distinctUntilChanged()
    );

    this.#subscription = combineLatest([debouncedQuery$, this.#modeSubject.pipe(distinctUntilChanged())]).pipe(
      tap(([term]) => {
        if (term.length >= 2) {
          this.isLoading = true;
        } else {
          this.resetResultsOnly();
        }
      }),
      switchMap(([term, mode]) => {
        if (term.length < 2) {
          return of(null);
        }
        return this.unifiedSearchService.search({
          query: term,
          mode,
          limit: 8,
          includeBooks: true,
          includePassages: true,
          includeNotes: true
        }).pipe(
          switchMap(resp => {
            if (resp && resp.searchEnabled && resp.meilisearchAvailable) {
              return of({kind: 'unified' as const, resp});
            }
            return this.runLocalCatalogFallback(term);
          }),
          catchError(() => this.runLocalCatalogFallback(term))
        );
      })
    ).subscribe(result => {
      this.isLoading = false;
      this.activeIndex = -1;
      if (!result) {
        this.resetResultsOnly();
        return;
      }
      if (result.kind === 'unified') {
        this.usingUnifiedBackend = true;
        this.effectiveMode = result.resp.effectiveMode;
        this.hybridAvailable = result.resp.hybridAvailable;
        this.processingTimeMs = result.resp.processingTimeMs;
        this.bookHits = result.resp.books || [];
        this.passageHits = result.resp.passages || [];
        this.noteHits = result.resp.notes || [];
        this.books = [];
      } else {
        this.usingUnifiedBackend = false;
        this.bookHits = [];
        this.passageHits = [];
        this.noteHits = [];
        this.books = result.books;
      }
      this.rebuildNavItems();
    });
  }

  private runLocalCatalogFallback(term: string) {
    const fallbackFilter = new HeaderFilter(of(term));
    return this.bookService.bookState$.pipe(
      switchMap(state => fallbackFilter.filter(state)),
      map(filtered => ({
        kind: 'fallback' as const,
        books: (filtered.books || []).slice(0, 30)
      })),
      catchError(() => of({kind: 'fallback' as const, books: [] as Book[]}))
    );
  }

  setMode(mode: SearchMode, event?: Event): void {
    event?.stopPropagation();
    if (this.searchMode === mode) return;
    this.searchMode = mode;
    this.#modeSubject.next(mode);
    this.searchInputEl?.nativeElement.focus();
  }

  onSearchInputChange(): void {
    this.#querySubject.next(this.searchQuery);
  }

  sanitizeHighlight(html: string | undefined | null): SafeHtml {
    if (!html) return '';
    const clean = DOMPurify.sanitize(html, {ALLOWED_TAGS: ['mark'], ALLOWED_ATTR: []});
    return this.sanitizer.bypassSecurityTrustHtml(clean);
  }

  getAuthorNames(authors: string[] | undefined): string {
    return authors && authors.length > 0 ? authors.join(', ') : this.t.translate('book.searcher.unknownAuthor');
  }

  getPublishedYear(publishedDate: string | undefined): string | null {
    if (!publishedDate) return null;
    const year = publishedDate.split('-')[0];
    return year && year.length === 4 ? year : null;
  }

  getSeriesInfo(seriesName: string | undefined, seriesNumber: number | null | undefined): string | null {
    if (!seriesName) return null;
    return seriesNumber ? `${seriesName} #${seriesNumber}` : seriesName;
  }

  onBookHitClick(hit: BookSearchHit): void {
    this.clearSearch();
    this.router.navigate(['/book', hit.bookId], {queryParams: {tab: 'view'}});
  }

  onBookClick(book: Book): void {
    this.clearSearch();
    this.router.navigate(['/book', book.id], {queryParams: {tab: 'view'}});
  }

  onPassageClick(hit: PassageSearchHit): void {
    const link = hit.deepLink;
    this.clearSearch();
    this.router.navigateByUrl(link);
  }

  onNoteClick(hit: NoteSearchHit): void {
    const link = hit.deepLink;
    this.clearSearch();
    this.router.navigateByUrl(link);
  }

  clearSearch(): void {
    this.searchQuery = '';
    this.#querySubject.next('');
    this.resetResultsOnly();
    this.isSearchFocused = false;
  }

  private resetResultsOnly(): void {
    this.bookHits = [];
    this.passageHits = [];
    this.noteHits = [];
    this.books = [];
    this.navItems = [];
    this.isLoading = false;
    this.activeIndex = -1;
  }

  private rebuildNavItems(): void {
    const items: SearchNavItem[] = [];
    for (const hit of this.bookHits) items.push({kind: 'book', hit});
    for (const b of this.books) items.push({kind: 'fallbackBook', book: b});
    for (const hit of this.passageHits) items.push({kind: 'passage', hit});
    for (const hit of this.noteHits) items.push({kind: 'note', hit});
    this.navItems = items;
  }

  get totalResultCount(): number {
    return this.navItems.length;
  }

  get isDropdownOpen(): boolean {
    return this.searchQuery.trim().length >= 2 && (this.isLoading || this.isSearchFocused || this.totalResultCount > 0);
  }

  @HostListener('document:keydown', ['$event'])
  onGlobalKeydown(event: KeyboardEvent): void {
    if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 'k') {
      event.preventDefault();
      this.isSearchFocused = true;
      this.searchInputEl?.nativeElement.focus();
      this.searchInputEl?.nativeElement.select();
    }
  }

  @HostListener('document:click', ['$event'])
  onDocumentClick(event: Event): void {
    if (!this.elRef.nativeElement.contains(event.target)) {
      this.isSearchFocused = false;
    }
  }

  onKeydown(event: KeyboardEvent): void {
    if (event.key === 'Escape') {
      this.clearSearch();
      (event.target as HTMLElement).blur();
      return;
    }

    // Shift+Enter explicitly switches into Concept / Hybrid mode without automatic cursor-jumping
    if (event.key === 'Enter' && event.shiftKey && this.hybridAvailable) {
      event.preventDefault();
      this.setMode(this.searchMode === 'LEXICAL' ? 'HYBRID' : 'LEXICAL');
      return;
    }

    if (!this.isDropdownOpen || this.navItems.length === 0) return;

    switch (event.key) {
      case 'ArrowDown':
        this.activeIndex = Math.min(this.activeIndex + 1, this.navItems.length - 1);
        event.preventDefault();
        break;
      case 'ArrowUp':
        this.activeIndex = Math.max(this.activeIndex - 1, 0);
        event.preventDefault();
        break;
      case 'Enter':
        if (this.activeIndex >= 0 && this.activeIndex < this.navItems.length) {
          event.preventDefault();
          this.activateNavItem(this.navItems[this.activeIndex]);
        }
        break;
    }
  }

  private activateNavItem(item: SearchNavItem): void {
    switch (item.kind) {
      case 'book':
        this.onBookHitClick(item.hit);
        break;
      case 'fallbackBook':
        this.onBookClick(item.book);
        break;
      case 'passage':
        this.onPassageClick(item.hit);
        break;
      case 'note':
        this.onNoteClick(item.hit);
        break;
    }
  }

  isNavActive(kind: SearchNavItem['kind'], id: number | string): boolean {
    if (this.activeIndex < 0 || this.activeIndex >= this.navItems.length) return false;
    const item = this.navItems[this.activeIndex];
    if (item.kind !== kind) return false;
    switch (item.kind) {
      case 'book':
        return item.hit.bookId === id;
      case 'fallbackBook':
        return item.book.id === id;
      case 'passage':
        return item.hit.id === id;
      case 'note':
        return item.hit.id === id;
    }
  }

  ngOnDestroy(): void {
    this.#subscription?.unsubscribe();
  }
}
