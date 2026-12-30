import {Component, ElementRef, HostListener, OnDestroy, OnInit, ViewChild, inject} from '@angular/core';
import {CommonModule, Location} from '@angular/common';
import {FormsModule} from '@angular/forms';
import {ActivatedRoute, Router} from '@angular/router';
import {
  NgxExtendedPdfViewerModule,
  NgxExtendedPdfViewerService,
  pdfDefaultOptions,
  ZoomType
} from 'ngx-extended-pdf-viewer';
import {forkJoin, Subject, Subscription} from 'rxjs';
import {debounceTime, map, switchMap, takeUntil} from 'rxjs/operators';
import {ProgressSpinner} from 'primeng/progressspinner';
import {MessageService} from 'primeng/api';
import {TranslocoPipe, TranslocoService} from '@jsverse/transloco';

import {PageTitleService} from '../../../shared/service/page-title.service';
import {BookService} from '../../book/service/book.service';
import {Book, BookSetting} from '../../book/model/book.model';
import {UserService} from '../../settings/user-management/user.service';
import {AuthService} from '../../../shared/service/auth.service';
import {API_CONFIG} from '../../../core/config/api-config';
import {PdfAnnotationService} from '../../../shared/service/pdf-annotation.service';
import {PdfStudyHighlights, pdfSelection} from './pdf-text-anchor';
import {AnnotationService} from '../../../shared/service/annotation.service';
import {ReadingSessionService} from '../../../shared/service/reading-session.service';
import {ReaderIconComponent} from '../ebook-reader/shared/icon.component';
import {
  TextSelectionAction,
  TextSelectionPopupComponent
} from '../ebook-reader/shared/selection-popup.component';
import {
  StudyWorkbenchComponent,
  StudyWorkbenchTab,
  WorkbenchJumpTarget
} from '../shared-study/study-workbench.component';
import {ReaderTtsBarComponent} from '../shared-study/reader-tts-bar.component';
import {ReaderTtsService} from '../shared-study/reader-tts.service';
import {StudyActionType} from '../shared-study/study-companion-api.service';

export type PdfPaperTheme = 'parchment' | 'original' | 'sepia' | 'forest' | 'amoled';
export type PdfMarginTrim = 'off' | 'comfort' | 'deep';

interface PaperThemeSpec {
  id: PdfPaperTheme;
  label: string;
  swatchBg: string;
  swatchFg: string;
  deskBg: string;
  chromeBg: string;
  chromeFg: string;
  isDark: boolean;
}

@Component({
  selector: 'app-pdf-reader',
  standalone: true,
  imports: [
    CommonModule,
    FormsModule,
    NgxExtendedPdfViewerModule,
    ProgressSpinner,
    TranslocoPipe,
    ReaderIconComponent,
    TextSelectionPopupComponent,
    StudyWorkbenchComponent,
    ReaderTtsBarComponent
  ],
  templateUrl: './pdf-reader.component.html',
  styleUrl: './pdf-reader.component.scss',
})
export class PdfReaderComponent implements OnInit, OnDestroy {
  private static readonly PAPER_THEME_KEY = 'maktabah_pdf_paper_theme';
  private static readonly MARGIN_TRIM_KEY = 'maktabah_pdf_margin_trim';

  @ViewChild('pdfStageEl') pdfStageEl?: ElementRef<HTMLElement>;
  @ViewChild(StudyWorkbenchComponent) workbenchComp?: StudyWorkbenchComponent;

  readonly paperThemes: PaperThemeSpec[] = [
    {
      id: 'parchment',
      label: 'Maktabah Parchment',
      swatchBg: '#faf6eb',
      swatchFg: '#1f2922',
      deskBg: '#e8e2d3',
      chromeBg: '#faf6eb',
      chromeFg: '#1f2922',
      isDark: false
    },
    {
      id: 'original',
      label: 'Original White',
      swatchBg: '#ffffff',
      swatchFg: '#1a1a1a',
      deskBg: '#dcdad3',
      chromeBg: '#f8f7f3',
      chromeFg: '#1b211e',
      isDark: false
    },
    {
      id: 'sepia',
      label: 'Evening Sepia',
      swatchBg: '#f1e5cb',
      swatchFg: '#4b3828',
      deskBg: '#d8c9ab',
      chromeBg: '#f1e7d0',
      chromeFg: '#433224',
      isDark: false
    },
    {
      id: 'forest',
      label: 'Forest Night',
      swatchBg: '#16231d',
      swatchFg: '#e8e5dc',
      deskBg: '#0d1612',
      chromeBg: '#14211b',
      chromeFg: '#e8e5dc',
      isDark: true
    },
    {
      id: 'amoled',
      label: 'AMOLED Pitch',
      swatchBg: '#050505',
      swatchFg: '#f2f2f2',
      deskBg: '#000000',
      chromeBg: '#0a0d0b',
      chromeFg: '#f0efe9',
      isDark: true
    }
  ];

  constructor() {
    pdfDefaultOptions.rangeChunkSize = 512 * 1024;
    pdfDefaultOptions.disableAutoFetch = true;
  }

  isLoading = true;
  totalPages = 0;
  canPrint = false;

  paperTheme: PdfPaperTheme = 'forest';
  marginTrim: PdfMarginTrim = 'off';
  showAppearanceMenu = false;
  showNativeMarkupBar = false;
  sidebarVisible = false;
  isFullscreen = false;

  rotation: 0 | 90 | 180 | 270 = 0;
  authorization = '';
  scrollMode: 0 | 1 | 2 | 3 = 0;
  pageViewMode: 'single' | 'book' | 'multiple' | 'infinite-scroll' = 'multiple';

  page = 1;
  pageInput = 1;
  spread: 'off' | 'even' | 'odd' = 'off';
  zoom: ZoomType = 'page-width';

  book: Book | null = null;
  bookTitle = '';
  bookData!: string;
  bookId!: number;
  bookFileId?: number;
  private altBookType?: string;
  private deepLinkPage?: number;
  private deepLinkHighlight?: string;

  // Floating selection popup state
  showSelectionPopup = false;
  popupPosition = {x: 0, y: 0};
  showPopupBelow = false;
  selectedText = '';
  private selectedPassage = '';
  private selection?: ReturnType<typeof pdfSelection>;
  private readonly studyHighlights = new PdfStudyHighlights();
  private selectionTimer?: ReturnType<typeof setTimeout>;
  private selectionStart?: PointerEvent;
  private longPress?: {x: number; y: number};

  // Study Workbench state
  workbenchOpen = false;
  workbenchDocked = false;
  workbenchTab: StudyWorkbenchTab = 'notes';
  studyContextPassage = '';
  pendingAiAction: StudyActionType | null = null;

  private readonly destroy$ = new Subject<void>();
  private annotationSaveSubject = new Subject<void>();
  private annotationSaveSubscription!: Subscription;
  private annotationsLoaded = false;

  private bookService = inject(BookService);
  private userService = inject(UserService);
  private authService = inject(AuthService);
  private messageService = inject(MessageService);
  private route = inject(ActivatedRoute);
  private router = inject(Router);
  private pageTitle = inject(PageTitleService);
  private readingSessionService = inject(ReadingSessionService);
  private location = inject(Location);
  private pdfViewerService = inject(NgxExtendedPdfViewerService);
  private pdfAnnotationService = inject(PdfAnnotationService);
  private structuredAnnotationService = inject(AnnotationService);
  private ttsService = inject(ReaderTtsService);
  private readonly t = inject(TranslocoService);

  get activeThemeSpec(): PaperThemeSpec {
    return this.paperThemes.find(p => p.id === this.paperTheme) || this.paperThemes[0];
  }

  get currentPageCfi(): string {
    return `pdf:page:${this.page || 1}`;
  }

  get currentPageLabel(): string {
    return `Page ${this.page || 1}${this.totalPages ? ' of ' + this.totalPages : ''}`;
  }

  ngOnInit(): void {
    const savedTheme = localStorage.getItem(PdfReaderComponent.PAPER_THEME_KEY) as PdfPaperTheme | null;
    if (savedTheme && this.paperThemes.some(t => t.id === savedTheme)) {
      this.paperTheme = savedTheme;
    } else {
      const appIsDark = document.documentElement.classList.contains('p-dark');
      this.paperTheme = appIsDark ? 'forest' : 'parchment';
    }

    const savedTrim = localStorage.getItem(PdfReaderComponent.MARGIN_TRIM_KEY) as PdfMarginTrim | null;
    if (savedTrim === 'off' || savedTrim === 'comfort' || savedTrim === 'deep') {
      this.marginTrim = savedTrim;
    }

    this.annotationSaveSubscription = this.annotationSaveSubject
      .pipe(debounceTime(1500))
      .subscribe(() => this.persistAnnotations());

    this.route.paramMap.pipe(takeUntil(this.destroy$)).subscribe((params) => {
      this.isLoading = true;
      this.bookId = +params.get('bookId')!;
      const qMap = this.route.snapshot.queryParamMap;
      this.altBookType = qMap.get('bookType') ?? undefined;
      const requestedFileId = qMap.get('fileId') ? +qMap.get('fileId')! : undefined;
      const requestedPage = qMap.get('page') ? +qMap.get('page')! : undefined;
      this.deepLinkPage = requestedPage && requestedPage > 0 ? requestedPage : undefined;
      this.deepLinkHighlight = qMap.get('highlight') ?? undefined;

      this.bookService.getBookByIdFromAPI(this.bookId, false).pipe(
        switchMap((book) => {
          this.book = book;
          this.bookTitle = book.metadata?.title || 'PDF Reader';
          if (requestedFileId) {
            const matched = [book.primaryFile, ...(book.alternativeFormats || [])]
              .find(f => f?.id === requestedFileId);
            this.bookFileId = matched?.id ?? requestedFileId;
          } else if (this.altBookType) {
            const altFile = book.alternativeFormats?.find(f => f.bookType === this.altBookType);
            this.bookFileId = altFile?.id;
          } else {
            this.bookFileId = book.primaryFile?.id;
          }

          return forkJoin([
            this.bookService.getBookSetting(this.bookId, this.bookFileId!),
            this.userService.getMyself()
          ]).pipe(map(([bookSetting, myself]) => ({book, bookSetting, myself})));
        }),
        takeUntil(this.destroy$)
      ).subscribe({
        next: ({book, bookSetting, myself}) => {
          this.pageTitle.setBookPageTitle(book);

          const globalOrIndividual = myself.userSettings.perBookSetting.pdf;
          if (globalOrIndividual === 'Global') {
            this.zoom = myself.userSettings.pdfReaderSetting.pageZoom || 'page-width';
            this.spread = myself.userSettings.pdfReaderSetting.pageSpread || 'off';
          } else {
            this.zoom = bookSetting.pdfSettings?.zoom || myself.userSettings.pdfReaderSetting.pageZoom || 'page-width';
            this.spread = bookSetting.pdfSettings?.spread || myself.userSettings.pdfReaderSetting.pageSpread || 'off';
          }

          this.canPrint = myself.permissions.canDownload || myself.permissions.admin;
          this.page = this.deepLinkPage || book.pdfProgress?.page || 1;
          this.pageInput = this.page;

          const queryParts: string[] = [];
          if (this.bookFileId != null) {
            queryParts.push(`fileId=${encodeURIComponent(String(this.bookFileId))}`);
          }
          if (this.altBookType) {
            queryParts.push(`bookType=${encodeURIComponent(this.altBookType)}`);
          }
          this.bookData = queryParts.length > 0
            ? `${API_CONFIG.BASE_URL}/api/v1/books/${this.bookId}/content?${queryParts.join('&')}`
            : `${API_CONFIG.BASE_URL}/api/v1/books/${this.bookId}/content`;
          const token = this.authService.getInternalAccessToken();
          this.authorization = token ? `Bearer ${token}` : '';
          this.isLoading = false;
        },
        error: () => {
          this.messageService.add({
            severity: 'error',
            summary: this.t.translate('common.error'),
            detail: this.t.translate('readerPdf.toast.failedToLoadBook')
          });
          this.isLoading = false;
        }
      });
    });
  }

  onPageChange(page: number | undefined): void {
    if (page === undefined) return;
    this.pageInput = page;
    if (page !== this.page) {
      this.page = page;
      this.updateProgress();
      const percentage = this.totalPages > 0 ? Math.round((this.page / this.totalPages) * 1000) / 10 : 0;
      this.readingSessionService.updateProgress(this.page.toString(), percentage);
    }
  }

  goToPageInput(): void {
    if (!this.totalPages) return;
    const clamped = Math.max(1, Math.min(this.totalPages, Math.floor(Number(this.pageInput) || 1)));
    this.page = clamped;
    this.pageInput = clamped;
  }

  prevPage(): void {
    if (this.page > 1) {
      this.page = this.page - 1;
      this.pageInput = this.page;
    }
  }

  nextPage(): void {
    if (!this.totalPages || this.page < this.totalPages) {
      this.page = this.page + 1;
      this.pageInput = this.page;
    }
  }

  setPaperTheme(theme: PdfPaperTheme): void {
    this.paperTheme = theme;
    localStorage.setItem(PdfReaderComponent.PAPER_THEME_KEY, theme);
  }

  cycleMarginTrim(): void {
    const order: PdfMarginTrim[] = ['off', 'comfort', 'deep'];
    const next = order[(order.indexOf(this.marginTrim) + 1) % order.length];
    this.setMarginTrim(next);
  }

  setMarginTrim(trim: PdfMarginTrim): void {
    this.marginTrim = trim;
    localStorage.setItem(PdfReaderComponent.MARGIN_TRIM_KEY, trim);
  }

  setZoomPreset(preset: ZoomType): void {
    this.zoom = preset;
    this.updateViewerSetting();
  }

  stepZoom(deltaPercent: number): void {
    const currentNumeric = typeof this.zoom === 'number' ? this.zoom : 110;
    const next = Math.max(50, Math.min(300, currentNumeric + deltaPercent));
    this.zoom = next;
    this.updateViewerSetting();
  }

  toggleTwoPageSpread(): void {
    this.spread = this.spread === 'off' ? 'odd' : 'off';
    this.updateViewerSetting();
  }

  rotateClockwise(): void {
    const next = ((this.rotation + 90) % 360) as 0 | 90 | 180 | 270;
    this.rotation = next;
  }

  onZoomChange(zoom: ZoomType): void {
    if (zoom !== this.zoom) {
      this.zoom = zoom;
      this.updateViewerSetting();
    }
  }

  onSpreadChange(spread: 'off' | 'even' | 'odd'): void {
    if (spread !== this.spread) {
      this.spread = spread;
      this.updateViewerSetting();
    }
  }

  private updateViewerSetting(): void {
    const bookSetting: BookSetting = {
      pdfSettings: {
        spread: this.spread,
        zoom: this.zoom,
      }
    };
    this.bookService.updateViewerSetting(bookSetting, this.bookId).subscribe();
  }

  updateProgress(): void {
    const percentage = this.totalPages > 0 ? Math.round((this.page / this.totalPages) * 1000) / 10 : 0;
    this.bookService.savePdfProgress(this.bookId, this.page, percentage, this.bookFileId).subscribe();
  }

  onPdfPagesLoaded(event: { pagesCount: number }): void {
    this.totalPages = event.pagesCount;
    if (this.deepLinkPage && this.deepLinkPage <= this.totalPages) {
      this.page = this.deepLinkPage;
      this.pageInput = this.deepLinkPage;
    }
    const percentage = this.totalPages > 0 ? Math.round((this.page / this.totalPages) * 1000) / 10 : 0;
    this.readingSessionService.startSession(this.bookId, 'PDF', this.page.toString(), percentage);
    this.readingSessionService.updateProgress(this.page.toString(), percentage);
    this.loadAnnotations();
    if (this.deepLinkHighlight) {
      const highlightTerm = this.deepLinkHighlight;
      this.deepLinkHighlight = undefined;
      setTimeout(() => this.runLocalPdfFind(highlightTerm), 350);
    }
  }

  // --- Floating Text-Selection Study Bar ---
  startSelection(event: PointerEvent): void {
    this.selectionStart = event.isPrimary ? event : undefined;
    this.longPress = undefined;
    clearTimeout(this.selectionTimer);
  }

  @HostListener('document:pointerup', ['$event'])
  @HostListener('document:pointercancel', ['$event'])
  finishSelection(event: PointerEvent): void {
    const start = this.selectionStart;
    if (!start || start.pointerId !== event.pointerId) return;
    this.selectionStart = undefined;
    if (event.type === 'pointerup' && event.pointerType === 'touch' && event.timeStamp - start.timeStamp >= 500
      && Math.hypot(event.clientX - start.clientX, event.clientY - start.clientY) < 10
      && start.target instanceof Element && start.target.closest('.textLayer')) {
      this.longPress = {x: event.clientX, y: event.clientY};
    }
    this.scheduleSelection();
  }

  @HostListener('document:selectionchange')
  scheduleSelection(): void {
    if (this.selectionStart || (this.showSelectionPopup && window.getSelection()?.isCollapsed)) return;
    clearTimeout(this.selectionTimer);
    this.selectionTimer = setTimeout(() => this.evaluatePdfTextSelection(), 80);
  }

  paintHighlights(preview?: TextSelectionAction): void {
    const stage = this.pdfStageEl?.nativeElement;
    if (!stage) return;
    this.studyHighlights.paint(stage, this.workbenchComp?.highlights ?? [], preview && this.selection ? {
      range: this.selection.range, style: preview.style ?? 'highlight', color: preview.color ?? '#FACC15'
    } : undefined);
  }

  private selectWordAt(selection: Selection, x: number, y: number): void {
    const caret = document.caretPositionFromPoint?.(x, y);
    const fallback = caret ? null : document.caretRangeFromPoint?.(x, y);
    const node = caret?.offsetNode ?? fallback?.startContainer;
    const offset = caret?.offset ?? fallback?.startOffset;
    if (!(node instanceof Text) || offset === undefined || !node.parentElement?.closest('.textLayer')
      || !this.pdfStageEl?.nativeElement.contains(node)) return;
    const segments = new Intl.Segmenter(undefined, {granularity: 'word'}).segment(node.data);
    // Hit testing returns the boundary after a glyph on its trailing half.
    const atCaret = segments.containing(offset);
    const word = atCaret?.isWordLike ? atCaret : segments.containing(offset - 1);
    if (!word?.isWordLike) return;
    const range = document.createRange();
    range.setStart(node, word.index);
    range.setEnd(node, word.index + word.segment.length);
    selection.removeAllRanges();
    selection.addRange(range);
  }

  private evaluatePdfTextSelection(): void {
    const sel = window.getSelection();
    const point = this.longPress;
    this.longPress = undefined;
    if (!sel) return;
    // Leave native handles alone. Some touch browsers only place a caret on long press.
    if (point && sel.isCollapsed) this.selectWordAt(sel, point.x, point.y);
    if (sel.isCollapsed || !sel.rangeCount) return;
    const text = sel.toString().replace(/\s+/g, ' ').trim();
    if (!text) {
      return;
    }

    const range = sel.getRangeAt(0);
    const stage = this.pdfStageEl?.nativeElement;
    if (!stage) return;
    this.selection = pdfSelection(stage, range);
    if (!this.selection) return;

    const rect = range.getBoundingClientRect();
    if (rect.width === 0 && rect.height === 0) return;

    const showBelow = rect.top < 165;
    this.selectedPassage = sel.toString().trim();
    this.selectedText = text;
    this.showPopupBelow = showBelow;
    this.popupPosition = {
      x: Math.max(158, Math.min(window.innerWidth - 158, rect.left + rect.width / 2)),
      y: showBelow ? rect.bottom + 12 : rect.top - 58
    };
    this.showSelectionPopup = true;
  }

  handleSelectionAction(action: TextSelectionAction): void {
    const text = (action.searchText || this.selectedText || '').trim();
    switch (action.type) {
      case 'select':
        if (text && navigator.clipboard) {
          navigator.clipboard.writeText(text);
        }
        this.dismissSelection();
        break;

      case 'preview':
        this.paintHighlights(action);
        break;

      case 'annotate':
        if (text && this.selection) {
          const {page, start, end} = this.selection;
          const anchor = `pdf:page:${page}#r${start}-${end}-${Date.now()}`;
          this.structuredAnnotationService.createAnnotation({
            bookId: this.bookId,
            cfi: anchor,
            text: (this.selectedPassage || text).slice(0, 4800),
            color: action.color || '#FACC15',
            style: action.style || 'highlight',
            chapterTitle: `Page ${page}`
          }).pipe(takeUntil(this.destroy$)).subscribe({
            next: () => {
              this.workbenchComp?.reloadNotesAndHighlights();
              this.messageService.add({
                severity: 'success',
                summary: 'Highlight saved',
                detail: `Saved highlight from Page ${page}`
              });
            },
            error: () => this.messageService.add({severity: 'error', summary: 'Could not save highlight'})
          });
        }
        this.dismissSelection();
        break;

      case 'note':
        this.studyContextPassage = text;
        this.openWorkbench('notes');
        this.dismissSelection();
        break;

      case 'search':
        this.studyContextPassage = text;
        this.openWorkbench('search');
        if (text) this.runLocalPdfFind(text);
        this.dismissSelection();
        break;

      case 'connections':
        this.studyContextPassage = text;
        this.openWorkbench('connections');
        this.dismissSelection();
        break;

      case 'ai':
        this.studyContextPassage = text;
        this.openWorkbench('ai');
        this.pendingAiAction = 'EXPLAIN';
        setTimeout(() => this.pendingAiAction = null, 100);
        this.dismissSelection();
        break;

      case 'tts':
        if (text) {
          this.ttsService.offer(this.bookId, this.selectedPassage || text, 'selection');
        }
        this.dismissSelection();
        break;

      default:
        this.dismissSelection();
        break;
    }
  }

  private dismissSelection(): void {
    this.showSelectionPopup = false;
    this.selectedText = '';
    this.selectedPassage = '';
    this.selection = null;
    this.paintHighlights();
    window.getSelection()?.removeAllRanges();
  }

  // --- Workbench & TTS ---
  toggleWorkbench(tab: StudyWorkbenchTab): void {
    if (this.workbenchOpen && this.workbenchTab === tab) {
      this.workbenchOpen = false;
    } else {
      this.openWorkbench(tab);
    }
  }

  openWorkbench(tab: StudyWorkbenchTab): void {
    this.workbenchTab = tab;
    this.workbenchOpen = true;
    this.showAppearanceMenu = false;
  }

  onWorkbenchJump(target: WorkbenchJumpTarget): void {
    if (target.pageNumber && target.pageNumber >= 1 && (!this.totalPages || target.pageNumber <= this.totalPages)) {
      this.page = target.pageNumber;
      this.pageInput = target.pageNumber;
    }
    if (target.query) {
      this.runLocalPdfFind(target.query);
    }
  }

  runLocalPdfFind(query: string): void {
    if (!query || !query.trim()) return;
    try {
      this.pdfViewerService.find(query.trim(), {highlightAll: true});
    } catch {
      // PDF text layer search is best-effort
    }
  }

  async togglePageReadAloud(): Promise<void> {
    if (this.ttsService.state.active || this.ttsService.passage()) {
      this.ttsService.stop();
      return;
    }
    if (this.selectedText) {
      this.ttsService.offer(this.bookId, this.selectedPassage || this.selectedText, 'selection');
      this.dismissSelection();
      return;
    }
    await this.speakPageAndAdvance(this.page);
  }

  private async speakPageAndAdvance(pageNum: number, device = false): Promise<void> {
    const requestId = this.ttsService.playbackId;
    try {
      const pageText = await this.pdfViewerService.getPageAsText(pageNum);
      if (requestId !== this.ttsService.playbackId || this.page !== pageNum) return;
      if (pageText && pageText.trim()) {
        const advance = () => {
          if (this.page !== pageNum || !this.totalPages || this.page >= this.totalPages) return;
          const turnId = this.ttsService.playbackId;
          this.nextPage();
          setTimeout(() => {
            if (turnId === this.ttsService.playbackId && this.page === pageNum + 1) {
              void this.speakPageAndAdvance(this.page, true);
            }
          }, 250);
        };
        if (device) this.ttsService.speakText(pageText, advance);
        else this.ttsService.offer(this.bookId, pageText, 'page', advance);
      } else {
        this.messageService.add({
          severity: 'info',
          summary: 'No selectable text on this page',
          detail: 'Image-only scanned pages require an embedded text layer for Read Aloud.'
        });
      }
    } catch {
      if (requestId === this.ttsService.playbackId) {
        this.messageService.add({severity: 'warn', summary: 'Could not read the text on this page'});
      }
    }
  }

  @HostListener('document:keydown', ['$event'])
  onKeydown(event: KeyboardEvent): void {
    const tag = (event.target as HTMLElement)?.tagName;
    const isInput = tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT';

    if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'f') {
      event.preventDefault();
      this.openWorkbench('search');
      return;
    }
    if (isInput) return;

    if (event.altKey && event.key.toLowerCase() === 'n') {
      event.preventDefault();
      this.toggleWorkbench('notes');
    } else if (event.key === 'Escape') {
      if (this.showSelectionPopup) {
        this.dismissSelection();
      } else if (this.showAppearanceMenu) {
        this.showAppearanceMenu = false;
      }
    }
  }

  @HostListener('document:fullscreenchange')
  onFullscreenChange(): void {
    this.isFullscreen = !!document.fullscreenElement;
  }

  toggleFullscreen(): void {
    if (document.fullscreenElement) {
      document.exitFullscreen?.();
    } else {
      document.documentElement.requestFullscreen?.();
    }
  }

  onAnnotationEditorEvent(): void {
    if (this.annotationsLoaded) {
      this.annotationSaveSubject.next();
    }
  }

  ngOnDestroy(): void {
    clearTimeout(this.selectionTimer);
    this.studyHighlights.clear();
    this.ttsService.stop();
    if (this.readingSessionService.isSessionActive()) {
      const percentage = this.totalPages > 0 ? Math.round((this.page / this.totalPages) * 1000) / 10 : 0;
      this.readingSessionService.endSession(this.page.toString(), percentage);
    }

    this.annotationSaveSubscription?.unsubscribe();
    this.persistAnnotations();
    this.updateProgress();
    this.destroy$.next();
    this.destroy$.complete();
  }

  closeReader = (): void => {
    this.ttsService.stop();
    if (this.readingSessionService.isSessionActive()) {
      const percentage = this.totalPages > 0 ? Math.round((this.page / this.totalPages) * 1000) / 10 : 0;
      this.readingSessionService.endSession(this.page.toString(), percentage);
    }
    if (window.history.length <= 2) {
      this.router.navigate(['/dashboard']);
    } else {
      this.location.back();
    }
  };

  private loadAnnotations(): void {
    this.pdfAnnotationService.getAnnotations(this.bookId).pipe(takeUntil(this.destroy$)).subscribe({
      next: (response) => {
        if (response?.data) {
          try {
            const annotations = JSON.parse(response.data);
            for (const annotation of annotations) {
              this.pdfViewerService.addEditorAnnotation(annotation);
            }
          } catch {
            // Ignore malformed legacy annotation JSON
          }
        }
        this.annotationsLoaded = true;
      },
      error: () => {
        this.annotationsLoaded = true;
      }
    });
  }

  private persistAnnotations(): void {
    if (!this.annotationsLoaded || !this.bookId) return;
    const serialized = this.pdfViewerService.getSerializedAnnotations();
    if (serialized && serialized.length > 0) {
      const cleaned = serialized.map(({id, ...rest}: any) => rest);
      const data = JSON.stringify(cleaned);
      this.pdfAnnotationService.saveAnnotations(this.bookId, data).subscribe();
    }
  }
}
