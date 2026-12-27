import {Component, ElementRef, inject, Input, OnDestroy, ViewChild} from '@angular/core';
import {RouterLink} from '@angular/router';
import {TranslocoDirective, TranslocoPipe} from '@jsverse/transloco';
import {BookCardComponent} from '../../../book/components/book-browser/book-card/book-card.component';
import {BookCardOverlayPreferenceService} from '../../../book/components/book-browser/book-card-overlay-preference.service';
import {Book} from '../../../book/model/book.model';
import {BookService} from '../../../book/service/book.service';
import {UrlHelperService} from '../../../../shared/service/url-helper.service';
import {ScrollerType} from '../../models/dashboard-config.model';

@Component({
  selector: 'app-dashboard-scroller',
  templateUrl: './dashboard-scroller.component.html',
  styleUrls: ['./dashboard-scroller.component.scss'],
  imports: [BookCardComponent, RouterLink, TranslocoDirective, TranslocoPipe],
  standalone: true
})
export class DashboardScrollerComponent implements OnDestroy {
  @Input() bookListType: ScrollerType | null = null;
  @Input() title!: string;
  @Input() books: Book[] | null = null;
  @Input() isMagicShelf = false;
  @Input() useSquareCovers = false;

  protected readonly overlays = inject(BookCardOverlayPreferenceService);
  private readonly service = inject(BookService);
  private readonly urls = inject(UrlHelperService);
  protected readonly reading = ScrollerType.LAST_READ;
  protected index = 0;
  protected atStart = true;
  protected atEnd = true;
  private observer?: ResizeObserver;
  private cachedBook?: Book;
  private cachedCover = '';

  @ViewChild('row') set row(ref: ElementRef<HTMLElement> | undefined) {
    this.observer?.disconnect();
    if (!ref) return;
    const element = ref.nativeElement;
    this.observer = new ResizeObserver(() => this.updateArrows(element));
    this.observer.observe(element);
    this.observer.observe(element.firstElementChild!);
  }

  ngOnDestroy() {
    this.observer?.disconnect();
  }

  updateArrows(row: HTMLElement) {
    this.atStart = row.scrollLeft < 2;
    this.atEnd = row.scrollLeft + row.clientWidth >= row.scrollWidth - 2;
  }

  scroll(row: HTMLElement, direction: number) {
    row.scrollBy({left: direction * row.clientWidth});
  }

  cycle(direction: number, count: number) {
    this.index = (this.index % count + direction + count) % count;
  }

  cover(book: Book) {
    if (this.cachedBook !== book) {
      this.cachedBook = book;
      this.cachedCover = this.urls.getCoverUrl(book.id, book.metadata?.coverUpdatedOn);
    }
    return this.cachedCover;
  }

  progress(book: Book) {
    const value = book.epubProgress?.percentage ?? book.pdfProgress?.percentage ??
      book.cbxProgress?.percentage ?? book.koreaderProgress?.percentage ?? book.koboProgress?.percentage ?? 0;
    return Math.max(0, Math.min(100, Math.round(value)));
  }

  resume(book: Book) {
    const alternate = book.alternativeFormats?.find(file => file.bookType && file.bookType !== 'AUDIOBOOK');
    const ebook = book.epubProgress ? 'EPUB' : book.pdfProgress ? 'PDF' : book.cbxProgress ? 'CBX' : alternate?.bookType;
    this.service.readBook(book.id, undefined, book.primaryFile?.bookType === 'AUDIOBOOK' ? ebook : undefined);
  }
}
