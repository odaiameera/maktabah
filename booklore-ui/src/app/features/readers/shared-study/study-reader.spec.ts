import {describe, expect, it, vi, beforeEach} from 'vitest';
import {NEVER, of, Subject} from 'rxjs';
import {StudyCompanionApiService} from './study-companion-api.service';
import {BookNoteV2Service} from '../../../shared/service/book-note-v2.service';
import {UnifiedSearchService, UnifiedSearchResponse} from '../../../shared/service/unified-search.service';
import {TestBed} from '@angular/core/testing';
import {provideHttpClient} from '@angular/common/http';
import {provideHttpClientTesting} from '@angular/common/http/testing';
import {provideRouter} from '@angular/router';
import {MessageService} from 'primeng/api';

import {ReaderTtsService} from './reader-tts.service';
import {StudyWorkbenchComponent, WorkbenchJumpTarget} from './study-workbench.component';
import {UrlHelperService} from '../../../shared/service/url-helper.service';

describe('Maktabah Study Reader Suite', () => {
  describe('ReaderTtsService', () => {
    let tts: ReaderTtsService;

    beforeEach(() => {
      TestBed.configureTestingModule({
        providers: [ReaderTtsService]
      });
      tts = TestBed.inject(ReaderTtsService);
    });

    it('cycles playback rates cleanly across all study speeds', () => {
      expect(tts.state.rate).toBe(1.0);
      tts.cycleRate();
      expect(tts.state.rate).toBe(1.25);
      tts.cycleRate();
      expect(tts.state.rate).toBe(1.5);
      tts.stop();
      expect(tts.state.active).toBe(false);
    });
  });

  describe('StudyWorkbenchComponent', () => {
    beforeEach(async () => {
      await TestBed.configureTestingModule({
        imports: [StudyWorkbenchComponent],
        providers: [
          provideHttpClient(),
          provideHttpClientTesting(),
          provideRouter([]),
          MessageService,
          {provide: UrlHelperService, useValue: {getThumbnailUrl: (id: number) => `/api/v1/media/book/${id}/thumbnail`}}
        ]
      }).compileComponents();
    });

    it('keeps the original source when saving a tutor response after navigating', () => {
      const c = TestBed.createComponent(StudyWorkbenchComponent).componentInstance;
      c.bookId = 42;
      c.currentLocationCfi = 'pdf:page:2';
      c.currentLocationLabel = 'Page 2';
      c.aiPassageInput = 'First quote';
      vi.spyOn(TestBed.inject(StudyCompanionApiService), 'runStudyAction').mockReturnValue(of({
        action: 'EXPLAIN', model: 'test', markdownContent: 'First answer', processingTimeMs: 1
      }));
      const save = vi.spyOn(TestBed.inject(BookNoteV2Service), 'createNote').mockReturnValue(NEVER);
      c.runAiAction('EXPLAIN');
      c.currentLocationCfi = 'pdf:page:9';
      c.currentLocationLabel = 'Page 9';
      c.aiPassageInput = 'Second quote';
      c.saveAiResultToNotes();
      expect(save).toHaveBeenCalledWith(expect.objectContaining({
        selectedText: 'First quote', cfi: expect.stringMatching(/^pdf:page:2#/), chapterTitle: 'Page 2'
      }));
    });

    it('ignores a stale response or fallback after another query or a clear', () => {
      const c = TestBed.createComponent(StudyWorkbenchComponent).componentInstance;
      c.bookId = 42;
      const old = new Subject<UnifiedSearchResponse>();
      const latest = new Subject<UnifiedSearchResponse>();
      vi.spyOn(TestBed.inject(UnifiedSearchService), 'searchInsideBook')
        .mockReturnValueOnce(old).mockReturnValueOnce(latest);
      const fallback = vi.spyOn(c.localSearchRequested, 'emit');
      c.inBookQuery = 'first';
      c.executeInBookSearch();
      c.inBookQuery = 'second';
      c.executeInBookSearch();
      latest.next({meilisearchAvailable: true, passages: [{id: 'second'}]} as UnifiedSearchResponse);
      old.error(new Error('late failure'));
      expect(c.inBookPassages[0]?.id).toBe('second');
      expect(fallback).not.toHaveBeenCalled();
      c.inBookQuery = '';
      c.onInBookSearchChange();
      expect(c.inBookPassages).toEqual([]);
    });

    it('invalidates previous results when the seed changes on a different tab', () => {
      const f = TestBed.createComponent(StudyWorkbenchComponent);
      const c = f.componentInstance;
      f.componentRef.setInput('bookId', 42);
      f.componentRef.setInput('isOpen', true);
      f.componentRef.setInput('contextPassage', 'first seed');
      f.detectChanges();
      const api = vi.spyOn(TestBed.inject(StudyCompanionApiService), 'findRelatedPassages')
        .mockReturnValueOnce(of({passages: [{id: 'first'}]} as UnifiedSearchResponse)).mockReturnValue(NEVER);
      c.selectTab('connections');
      c.selectTab('notes');
      f.componentRef.setInput('contextPassage', 'next seed');
      f.detectChanges();
      c.selectTab('connections');
      expect(api).toHaveBeenLastCalledWith(expect.objectContaining({text: 'next seed'}));
      expect(c.relatedPassages).toEqual([]);
    });

    it('clears the previous book’s draft, highlights and tutor output on book change', () => {
      const f = TestBed.createComponent(StudyWorkbenchComponent);
      const c = f.componentInstance;
      f.componentRef.setInput('bookId', 42);
      f.detectChanges();
      c.aiResultMarkdown = 'old';
      c.quickNoteText = 'draft';
      c.editingNoteId = 1;
      f.componentRef.setInput('bookId', 43);
      f.detectChanges();
      expect(c.aiResultMarkdown).toBe('');
      expect(c.quickNoteText).toBe('');
      expect(c.editingNoteId).toBeNull();
    });

    it('parses pdf:page:{N} and EPUB CFI anchors into accurate reader jump targets', () => {
      const fixture = TestBed.createComponent(StudyWorkbenchComponent);
      const comp = fixture.componentInstance;
      comp.bookId = 42;
      comp.readerFormat = 'PDF';

      const emitted: WorkbenchJumpTarget[] = [];
      comp.jumpToLocation.subscribe(t => emitted.push(t));

      comp.jumpFromAnchor('pdf:page:118#1700000000');
      comp.jumpFromAnchor('epubcfi(/6/8!/4/2/1:0)');

      expect(emitted).toEqual([
        {pageNumber: 118},
        {cfi: 'epubcfi(/6/8!/4/2/1:0)'}
      ]);
    });

    it('offers a saved highlight without jumping or starting the local tutor', () => {
      const fixture = TestBed.createComponent(StudyWorkbenchComponent);
      fixture.componentRef.setInput('bookId', 42);
      fixture.componentRef.setInput('isOpen', true);
      fixture.detectChanges();
      const workbench = fixture.componentInstance;
      const tts = TestBed.inject(ReaderTtsService);
      const jump = vi.spyOn(workbench, 'jumpFromAnchor');
      const play = vi.spyOn(tts.narration, 'play');
      workbench.highlights = [{id: 4, bookId: 42, cfi: 'pdf:page:2', text: 'print(42)',
        color: '#FACC15', style: 'highlight', createdAt: ''}];
      fixture.changeDetectorRef.markForCheck();
      fixture.detectChanges();
      const button = fixture.nativeElement.querySelector('button[title="Listen or explain"]') as HTMLButtonElement;
      expect(button).toBeTruthy();
      button.click();
      expect(tts.passage()).toMatchObject({bookId: 42, scope: 'selection', text: 'print(42)'});
      expect(workbench.activeTab).toBe('notes');
      expect(jump).not.toHaveBeenCalled();
      expect(play).not.toHaveBeenCalled();
      fixture.componentRef.setInput('bookId', 43);
      fixture.detectChanges();
      expect(tts.passage()).toBeNull();
    });

    it('filters margin notes and highlights by search text and color swatch', () => {
      const fixture = TestBed.createComponent(StudyWorkbenchComponent);
      const comp = fixture.componentInstance;
      comp.bookId = 42;
      comp.notes = [
        {id: 1, bookId: 42, cfi: 'pdf:page:5', noteContent: 'العمران البشري عند ابن خلدون', color: '#FACC15', createdAt: ''},
        {id: 2, bookId: 42, cfi: 'pdf:page:9', noteContent: 'Epistemology notes', color: '#38BDF8', createdAt: ''}
      ];

      comp.selectedColorFilter = '#FACC15';
      expect(comp.filteredNotes.map(n => n.id)).toEqual([1]);

      comp.selectedColorFilter = null;
      comp.notesFilterQuery = 'epistemology';
      expect(comp.filteredNotes.map(n => n.id)).toEqual([2]);
    });
  });
});