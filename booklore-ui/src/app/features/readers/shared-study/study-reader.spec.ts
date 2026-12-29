import {describe, expect, it, vi, beforeEach} from 'vitest';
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
