import {TestBed} from '@angular/core/testing';
import {beforeEach, describe, expect, it, vi} from 'vitest';
import {BookCardOverlayPreferenceService} from '../../../book/components/book-browser/book-card-overlay-preference.service';
import {BookService} from '../../../book/service/book.service';
import {UrlHelperService} from '../../../../shared/service/url-helper.service';
import {DashboardScrollerComponent} from './dashboard-scroller.component';
import {DEFAULT_DASHBOARD_CONFIG, ScrollerType} from '../../models/dashboard-config.model';

describe('Dashboard reading widget', () => {
  const readBook = vi.fn();
  let widget: DashboardScrollerComponent;
  const book = {id: 42, libraryName: 'Classics', libraryId: 1};

  beforeEach(() => {
    readBook.mockClear();
    TestBed.configureTestingModule({providers: [
      {provide: BookService, useValue: {readBook}},
      {provide: UrlHelperService, useValue: {}},
      {provide: BookCardOverlayPreferenceService, useValue: {}}
    ]});
    widget = TestBed.runInInjectionContext(() => new DashboardScrollerComponent());
  });

  it('starts with reading and supplies a book limit for every default section', () => {
    expect(DEFAULT_DASHBOARD_CONFIG.scrollers[0].type).toBe(ScrollerType.LAST_READ);
    for (const section of DEFAULT_DASHBOARD_CONFIG.scrollers) expect(section.maxItems).toBeGreaterThan(0);
  });

  it('rounds synced progress and keeps the bar within bounds', () => {
    expect(widget.progress({...book, koboProgress: {percentage: 43.8}})).toBe(44);
    expect(widget.progress({...book, koreaderProgress: {percentage: 120}})).toBe(100);
    expect(widget.progress({...book, pdfProgress: {page: 1, percentage: -2}})).toBe(0);
  });

  it('resumes the ebook when an audiobook is the primary file', () => {
    widget.resume({...book, primaryFile: {id: 1, bookId: book.id, bookType: 'AUDIOBOOK'},
      epubProgress: {cfi: 'example', percentage: 23}});
    expect(readBook).toHaveBeenCalledWith(book.id, undefined, 'EPUB');
  });
});
