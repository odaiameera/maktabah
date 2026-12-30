import {Component, EventEmitter, Input, OnChanges, OnDestroy, OnInit, Output, SimpleChanges, inject} from '@angular/core';
import {CommonModule} from '@angular/common';
import {FormsModule} from '@angular/forms';
import {DomSanitizer, SafeHtml} from '@angular/platform-browser';
import {Router} from '@angular/router';
import {Subject, of} from 'rxjs';
import {catchError, debounceTime, takeUntil} from 'rxjs/operators';
import DOMPurify from 'dompurify';
import showdown from 'showdown';
import {MessageService} from 'primeng/api';

import {ReaderTtsService} from './reader-tts.service';
import {ReaderIconComponent} from '../ebook-reader/shared/icon.component';
import {Annotation, AnnotationService} from '../../../shared/service/annotation.service';
import {BookNoteV2, BookNoteV2Service} from '../../../shared/service/book-note-v2.service';
import {
  NoteSearchHit,
  PassageSearchHit,
  SearchMode,
  UnifiedSearchService
} from '../../../shared/service/unified-search.service';
import {
  StudyActionType,
  StudyCapabilitiesResponse,
  StudyCompanionApiService
} from './study-companion-api.service';
import {UrlHelperService} from '../../../shared/service/url-helper.service';

export type StudyWorkbenchTab = 'notes' | 'search' | 'connections' | 'ai';

export interface WorkbenchJumpTarget {
  cfi?: string;
  pageNumber?: number;
  spineIndex?: number;
  spineHref?: string;
  query?: string;
}

@Component({
  selector: 'app-study-workbench',
  standalone: true,
  imports: [CommonModule, FormsModule, ReaderIconComponent],
  templateUrl: './study-workbench.component.html',
  styleUrls: ['./study-workbench.component.scss']
})
export class StudyWorkbenchComponent implements OnInit, OnChanges, OnDestroy {
  private static readonly DOCK_PREF_KEY = 'maktabah_study_workbench_docked';

  @Input({required: true}) bookId!: number;
  @Input() bookFileId?: number;
  @Input() bookTitle = '';
  @Input() readerFormat: 'EPUB' | 'PDF' = 'EPUB';
  @Input() currentLocationCfi = '';
  @Input() currentLocationLabel = '';
  @Input() isOpen = false;
  @Input() activeTab: StudyWorkbenchTab = 'notes';
  @Input() contextPassage = '';
  @Input() autoRunAiAction: StudyActionType | null = null;
  @Input() themeBg = '#1a241f';
  @Input() themeFg = '#eae8e1';
  @Input() isDark = true;

  /** Optional local in-book fallback results (e.g. from foliate-js CFI search before Meilisearch finishes indexing) */
  @Input() localFallbackResults: Array<{cfi: string; snippet: string; sectionLabel?: string}> = [];
  @Input() isLocalSearching = false;

  @Output() closed = new EventEmitter<void>();
  @Output() tabChange = new EventEmitter<StudyWorkbenchTab>();
  @Output() dockedChange = new EventEmitter<boolean>();
  @Output() jumpToLocation = new EventEmitter<WorkbenchJumpTarget>();
  @Output() localSearchRequested = new EventEmitter<string>();
  @Output() highlightsUpdated = new EventEmitter<void>();
  @Output() annotationsChanged = new EventEmitter<void>();

  protected readonly tts = inject(ReaderTtsService);
  private readonly studyApi = inject(StudyCompanionApiService);
  private readonly searchApi = inject(UnifiedSearchService);
  private readonly noteV2Service = inject(BookNoteV2Service);
  private readonly annotationService = inject(AnnotationService);
  private readonly sanitizer = inject(DomSanitizer);
  private readonly router = inject(Router);
  private readonly messageService = inject(MessageService);
  protected readonly urlHelper = inject(UrlHelperService);

  private readonly destroy$ = new Subject<void>();
  private readonly cancelSearch$ = new Subject<void>();
  private readonly cancelConnections$ = new Subject<void>();
  private readonly cancelReload$ = new Subject<void>();
  private readonly bookChanged$ = new Subject<void>();
  private readonly searchTrigger$ = new Subject<void>();
  private readonly markdownConverter = new showdown.Converter({
    tables: true,
    simplifiedAutoLink: true,
    strikethrough: true,
    tasklists: true
  });

  isDocked = true;

  // Notes & Highlights state
  notes: BookNoteV2[] = [];
  highlights: Annotation[] = [];
  notesFilterQuery = '';
  selectedColorFilter: string | null = null;
  quickNoteText = '';
  quickNoteQuote = '';
  quickNoteColor = '#FACC15';
  editingNoteId: number | null = null;
  isExporting = false;

  readonly noteColors = ['#FACC15', '#4ADE80', '#38BDF8', '#F472B6', '#FB923C'];

  // In-book Search state
  inBookQuery = '';
  inBookMode: SearchMode = 'LEXICAL';
  isSearchingBook = false;
  inBookPassages: PassageSearchHit[] = [];
  inBookNotes: NoteSearchHit[] = [];
  inBookLatencyMs = 0;

  // Cross-Library Connections state
  connectionSeedText = '';
  isLoadingConnections = false;
  relatedPassages: PassageSearchHit[] = [];
  relatedNotes: NoteSearchHit[] = [];

  // AI Study Companion state
  capabilities: StudyCapabilitiesResponse | null = null;
  aiPassageInput = '';
  selectedAiAction: StudyActionType = 'EXPLAIN';
  selectedModel = '';
  isRunningAi = false;
  private aiSource?: {bookId: number; cfi: string; label: string; text: string; action: StudyActionType};
  private readonly cancelAi$ = new Subject<void>();
  aiResultMarkdown = '';
  aiResultHtml: SafeHtml = '';
  aiError = '';

  ngOnInit(): void {
    const savedDock = localStorage.getItem(StudyWorkbenchComponent.DOCK_PREF_KEY);
    this.isDocked = savedDock !== 'false' && window.innerWidth >= 1024;

    this.loadCapabilities();
    if (this.bookId) {
      this.reloadNotesAndHighlights();
    }

    this.searchTrigger$.pipe(
      debounceTime(220),
      takeUntil(this.destroy$)
    ).subscribe(() => this.executeInBookSearch());
  }

  ngOnChanges(changes: SimpleChanges): void {
    if (['bookId', 'bookFileId'].some(key => changes[key] && !changes[key].firstChange)) {
      this.tts.stop();
      this.bookChanged$.next();
      this.cancelAi$.next();
      this.aiSource = undefined;
      this.aiPassageInput = this.aiResultMarkdown = this.aiError = '';
      this.aiResultHtml = '';
      this.isRunningAi = this.isExporting = false;
      this.resetComposer();
      this.notes = [];
      this.highlights = [];
      this.notesFilterQuery = this.inBookQuery = this.connectionSeedText = '';
      this.selectedColorFilter = null;
      this.clearSearch();
      this.clearConnections();
      this.reloadNotesAndHighlights();
    }
    if (changes['isOpen']) {
      // The parent has already checked its workspace class during this change detection pass.
      queueMicrotask(() => this.dockedChange.emit(this.isOpen && this.isDocked));
    }
    if (changes['contextPassage']) {
      const trimmed = this.contextPassage.trim();
      if (this.editingNoteId === null) this.quickNoteQuote = trimmed;
      this.connectionSeedText = this.aiPassageInput = trimmed;
      this.clearConnections();
    }
    if (changes['contextPassage'] || changes['activeTab'] || changes['isOpen']) {
      this.loadConnectionsIfNeeded();
    }
    if (changes['autoRunAiAction'] && this.autoRunAiAction && this.aiPassageInput) {
      this.runAiAction(this.autoRunAiAction);
    }
  }

  ngOnDestroy(): void {
    this.destroy$.next();
    this.destroy$.complete();
  }

  toggleDocked(): void {
    this.isDocked = !this.isDocked;
    localStorage.setItem(StudyWorkbenchComponent.DOCK_PREF_KEY, String(this.isDocked));
    this.dockedChange.emit(this.isOpen && this.isDocked);
  }

  closeWorkbench(): void {
    this.dockedChange.emit(false);
    this.closed.emit();
  }

  selectTab(tab: StudyWorkbenchTab): void {
    this.activeTab = tab;
    this.tabChange.emit(tab);
    this.loadConnectionsIfNeeded();
  }

  private loadConnectionsIfNeeded(): void {
    if (this.isOpen && this.activeTab === 'connections' && !this.isLoadingConnections
      && !this.relatedPassages.length && !this.relatedNotes.length) {
      this.fetchConnections();
    }
  }

  reloadNotesAndHighlights(): void {
    this.cancelReload$.next();
    if (!this.bookId) return;
    this.noteV2Service.getNotesForBook(this.bookId)
      .pipe(catchError(() => of([])), takeUntil(this.cancelReload$), takeUntil(this.destroy$))
      .subscribe(list => this.notes = list || []);

    this.annotationService.getAnnotationsForBook(this.bookId)
      .pipe(catchError(() => of([])), takeUntil(this.cancelReload$), takeUntil(this.destroy$))
      .subscribe(list => {
        this.highlights = list || [];
        this.highlightsUpdated.emit();
      });
  }

  saveQuickMarginNote(): void {
    const content = this.quickNoteText.trim();
    if (!content || !this.bookId) return;

    if (this.editingNoteId != null) {
      this.noteV2Service.updateNote(this.editingNoteId, {
        noteContent: content,
        color: this.quickNoteColor,
        chapterTitle: this.currentLocationLabel || undefined
      }).pipe(takeUntil(this.bookChanged$), takeUntil(this.destroy$)).subscribe({
        next: () => {
          this.resetComposer();
          this.reloadNotesAndHighlights();
        }
      });
      return;
    }

    const anchorCfi = this.currentLocationCfi
      || (this.readerFormat === 'PDF' ? 'pdf:page:1' : 'epub:note');

    this.noteV2Service.createNote({
      bookId: this.bookId,
      cfi: anchorCfi + (this.notes.some(n => n.cfi === anchorCfi) ? `#${Date.now()}` : ''),
      selectedText: this.quickNoteQuote || undefined,
      noteContent: content,
      color: this.quickNoteColor,
      chapterTitle: this.currentLocationLabel || undefined
    }).pipe(takeUntil(this.bookChanged$), takeUntil(this.destroy$)).subscribe({
      next: () => {
        this.resetComposer();
        this.reloadNotesAndHighlights();
      },
      error: () => {
        this.messageService.add({
          severity: 'error',
          summary: 'Could not save note',
          detail: 'Please check your connection and try again.'
        });
      }
    });
  }

  startEditNote(note: BookNoteV2, event: Event): void {
    event.stopPropagation();
    this.editingNoteId = note.id;
    this.quickNoteText = note.noteContent;
    this.quickNoteQuote = note.selectedText || '';
    this.quickNoteColor = note.color || '#FACC15';
  }

  resetComposer(): void {
    this.editingNoteId = null;
    this.quickNoteText = '';
    this.quickNoteQuote = '';
  }

  deleteMarginNote(noteId: number, event: Event): void {
    event.stopPropagation();
    this.noteV2Service.deleteNote(noteId).pipe(takeUntil(this.bookChanged$), takeUntil(this.destroy$)).subscribe(() => {
      this.notes = this.notes.filter(n => n.id !== noteId);
    });
  }

  deleteHighlight(annotationId: number, event: Event): void {
    event.stopPropagation();
    this.annotationService.deleteAnnotation(annotationId).pipe(takeUntil(this.bookChanged$), takeUntil(this.destroy$)).subscribe(() => {
      this.highlights = this.highlights.filter(h => h.id !== annotationId);
      this.highlightsUpdated.emit();
      this.annotationsChanged.emit();
    });
  }

  get filteredNotes(): BookNoteV2[] {
    const q = this.notesFilterQuery.trim().toLowerCase();
    return this.notes.filter(n => {
      if (this.selectedColorFilter && n.color !== this.selectedColorFilter) return false;
      if (!q) return true;
      return n.noteContent.toLowerCase().includes(q)
        || (n.selectedText?.toLowerCase().includes(q) ?? false)
        || (n.chapterTitle?.toLowerCase().includes(q) ?? false);
    });
  }

  get filteredHighlights(): Annotation[] {
    const q = this.notesFilterQuery.trim().toLowerCase();
    return this.highlights.filter(h => {
      if (this.selectedColorFilter && h.color !== this.selectedColorFilter) return false;
      if (!q) return true;
      return h.text.toLowerCase().includes(q)
        || (h.note?.toLowerCase().includes(q) ?? false)
        || (h.chapterTitle?.toLowerCase().includes(q) ?? false);
    });
  }

  jumpFromAnchor(cfi: string): void {
    if (!cfi) return;
    const cleanCfi = cfi.split('#')[0];
    if (cleanCfi.startsWith('pdf:page:')) {
      const page = parseInt(cleanCfi.substring('pdf:page:'.length), 10);
      if (!isNaN(page) && page > 0) {
        this.jumpToLocation.emit({pageNumber: page});
      }
      return;
    }
    const numericPage = parseInt(cleanCfi, 10);
    if (this.readerFormat === 'PDF' && !isNaN(numericPage) && numericPage > 0) {
      this.jumpToLocation.emit({pageNumber: numericPage});
      return;
    }
    this.jumpToLocation.emit({cfi: cleanCfi});
  }

  exportMarkdownStudyGuide(): void {
    if (!this.bookId || this.isExporting) return;
    this.isExporting = true;
    this.studyApi.exportMarkdown(this.bookId).pipe(takeUntil(this.bookChanged$), takeUntil(this.destroy$)).subscribe({
      next: (blob) => {
        this.isExporting = false;
        const safeName = (this.bookTitle || `book-${this.bookId}`)
          .replace(/[<>:"/\\|?*\x00-\x1F]/g, '')
          .trim()
          .replace(/\s+/g, '-')
          .slice(0, 70) || `book-${this.bookId}`;
        const url = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = url;
        a.download = `${safeName}-study-notes.md`;
        a.click();
        URL.revokeObjectURL(url);
      },
      error: () => {
        this.isExporting = false;
      }
    });
  }

  // --- In-Book Search ---
  private clearSearch(): void {
    this.cancelSearch$.next();
    this.isSearchingBook = false;
    this.inBookLatencyMs = 0;
    this.inBookPassages = [];
    this.inBookNotes = [];
  }

  onInBookSearchChange(): void {
    // Invalidate immediately, not at the end of the debounce window.
    this.clearSearch();
    this.searchTrigger$.next();
  }

  setInBookMode(mode: SearchMode): void {
    if (this.inBookMode === mode) return;
    this.inBookMode = mode;
    if (this.inBookQuery.trim().length >= 2) {
      this.executeInBookSearch();
    }
  }

  executeInBookSearch(): void {
    const q = this.inBookQuery.trim();
    this.clearSearch();
    if (q.length < 2) return;
    this.isSearchingBook = true;
    this.searchApi.searchInsideBook(this.bookId, q, this.bookFileId, this.inBookMode, 30)
      .pipe(catchError(() => of(null)), takeUntil(this.cancelSearch$), takeUntil(this.destroy$))
      .subscribe(resp => {
        this.isSearchingBook = false;
        if (resp && resp.meilisearchAvailable && ((resp.passages?.length || 0) > 0 || (resp.notes?.length || 0) > 0)) {
          this.inBookPassages = resp.passages || [];
          this.inBookNotes = resp.notes || [];
          this.inBookLatencyMs = resp.processingTimeMs;
        } else {
          this.inBookPassages = [];
          this.inBookNotes = [];
          // Trigger local reader search fallback (e.g. foliate-js CFI scanner or PDF find)
          this.localSearchRequested.emit(q);
        }
      });
  }

  onInBookPassageClick(hit: PassageSearchHit): void {
    this.jumpToLocation.emit({
      pageNumber: hit.pageNumber,
      spineIndex: hit.spineIndex,
      spineHref: hit.spineHref,
      query: this.inBookQuery.trim()
    });
  }

  // --- Cross-Library Connections ---
  clearConnections(): void {
    this.cancelConnections$.next();
    this.isLoadingConnections = false;
    this.relatedPassages = [];
    this.relatedNotes = [];
  }

  fetchConnections(): void {
    this.clearConnections();
    const seed = this.connectionSeedText.trim();
    if (seed.length < 3) return;
    this.isLoadingConnections = true;
    this.studyApi.findRelatedPassages({
      currentBookId: this.bookId,
      text: seed,
      limit: 6
    }).pipe(catchError(() => of(null)), takeUntil(this.cancelConnections$), takeUntil(this.destroy$)).subscribe(resp => {
      this.isLoadingConnections = false;
      this.relatedPassages = resp?.passages || [];
      this.relatedNotes = resp?.notes || [];
    });
  }

  openExternalDeepLink(deepLink: string): void {
    if (!deepLink) return;
    this.router.navigateByUrl(deepLink);
  }

  // --- AI Study Companion ---
  private loadCapabilities(): void {
    this.studyApi.getCapabilities().pipe(catchError(() => of(null)), takeUntil(this.destroy$)).subscribe(cap => {
      this.capabilities = cap;
      if (cap?.activeChatModel) {
        this.selectedModel = cap.activeChatModel;
      }
    });
  }

  runAiAction(action: StudyActionType): void {
    this.selectedAiAction = action;
    const text = this.aiPassageInput.trim();
    if (!text) return;

    this.cancelAi$.next();
    this.aiSource = {bookId: this.bookId, cfi: this.currentLocationCfi, label: this.currentLocationLabel, text, action};
    this.isRunningAi = true;
    this.aiError = '';
    this.aiResultMarkdown = '';
    this.aiResultHtml = '';

    this.studyApi.runStudyAction({
      bookId: this.bookId,
      action,
      selectedText: text,
      chapterTitle: this.currentLocationLabel || undefined,
      preferredModel: this.selectedModel || undefined
    }).pipe(takeUntil(this.cancelAi$), takeUntil(this.destroy$)).subscribe({
      next: (resp) => {
        this.isRunningAi = false;
        this.aiResultMarkdown = resp.markdownContent;
        const rendered = this.markdownConverter.makeHtml(resp.markdownContent || '');
        const clean = DOMPurify.sanitize(rendered);
        this.aiResultHtml = this.sanitizer.bypassSecurityTrustHtml(clean);
      },
      error: (err) => {
        this.isRunningAi = false;
        this.aiError = err?.error?.message
          || this.capabilities?.hintMessage
          || 'Ollama chat model unavailable. Pull a local model (e.g. ollama pull qwen2.5:7b) to enable AI study aids.';
      }
    });
  }

  saveAiResultToNotes(): void {
    const source = this.aiSource;
    if (!this.aiResultMarkdown || !source || source.bookId !== this.bookId) return;
    const anchorCfi = source.cfi || (this.readerFormat === 'PDF' ? 'pdf:page:1' : 'epub:ai');
    this.noteV2Service.createNote({
      bookId: source.bookId,
      cfi: `${anchorCfi}#ai-${Date.now()}`,
      selectedText: source.text.slice(0, 1200),
      noteContent: `[${source.action}] ` + this.aiResultMarkdown,
      color: '#38BDF8',
      chapterTitle: source.label || undefined
    }).pipe(takeUntil(this.bookChanged$), takeUntil(this.destroy$)).subscribe(() => {
      this.reloadNotesAndHighlights();
      this.selectTab('notes');
    });
  }

  sanitizeMarkSnippet(html: string | undefined): SafeHtml {
    if (!html) return '';
    return this.sanitizer.bypassSecurityTrustHtml(
      DOMPurify.sanitize(html, {ALLOWED_TAGS: ['mark'], ALLOWED_ATTR: []})
    );
  }
}
