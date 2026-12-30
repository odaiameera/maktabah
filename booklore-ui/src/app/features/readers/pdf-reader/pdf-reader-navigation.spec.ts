import {describe, expect, it, vi} from 'vitest';
import {PdfReaderComponent} from './pdf-reader.component';

describe('PDF navigation while narration loads', () => {
  function reader(spread: 'odd' | 'even' | 'off', page: number, requestedLeaf?: number) {
    let follow = true;
    return Object.assign(Object.create(PdfReaderComponent.prototype), {
      page, requestedLeaf, spread, totalPages: 14,
      listening: {
        engine: () => 'cloud', following: () => follow, cursor: () => ({page}),
        browse: vi.fn(() => { follow = false; })
      },
      updateProgress: vi.fn(), readingSessionService: {updateProgress: vi.fn()}
    });
  }

  it('keeps a scrollbar jump made before the first narration callback', () => {
    const r = reader('odd', 13);
    r.onPageChange(1);
    expect(r.listening.following()).toBe(false);
    expect(r.pageInput).toBe(1);
    expect(r.page).toBe(1);
    expect(r.listening.cursor().page).toBe(13);
  });

  it('keeps following for the same spread and intentional narration turns', () => {
    const r = reader('odd', 12);
    r.onPageChange(11);
    expect(r.listening.following()).toBe(true);
    r.requestedLeaf = 13;
    r.onPageChange(13);
    expect(r.listening.following()).toBe(true);
    expect(r.page).toBe(13);
  });

  it('honours the last workbench jump made while the PDF is loading', () => {
    const r = reader('odd', 1);
    r.totalPages = 0;
    r.listening.engine = () => null;
    r.listening.attach = vi.fn();
    r.readingSessionService.startSession = vi.fn();
    r.loadAnnotations = vi.fn();
    r.onWorkbenchJump({pageNumber: 5});
    r.onWorkbenchJump({pageNumber: 12});
    r.onPdfPagesLoaded({pagesCount: 14});
    r.onPageChange(11);
    expect(r.page).toBe(12);
    expect(r.pageInput).toBe(12);
    expect(r.readingSessionService.startSession).toHaveBeenCalledOnce();
  });

  it('distinguishes single pages from even spreads', () => {
    const single = reader('off', 12);
    single.onPageChange(13);
    expect(single.listening.following()).toBe(false);
    const even = reader('even', 12);
    even.onPageChange(13);
    expect(even.listening.following()).toBe(true);
    even.onPageChange(14);
    expect(even.listening.following()).toBe(false);
  });
});
