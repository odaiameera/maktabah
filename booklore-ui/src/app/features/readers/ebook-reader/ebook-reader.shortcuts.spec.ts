import {expect, it} from 'vitest';
import {Subject} from 'rxjs';
import {EbookReaderComponent} from './ebook-reader.component';

it('switches from Notes to Search by shortcut, then closes the same tab', () => {
  const events$ = new Subject<{type: string}>();
  const reader = Object.assign(Object.create(EbookReaderComponent.prototype), {
    destroy$: new Subject<void>(), viewManager: {events$}, workbenchOpen: true, workbenchTab: 'notes'
  });
  reader.subscribeToViewEvents();
  events$.next({type: 'toggle-search'});
  expect(reader.workbenchTab).toBe('search');
  expect(reader.workbenchOpen).toBe(true);
  events$.next({type: 'toggle-search'});
  expect(reader.workbenchOpen).toBe(false);
  events$.complete();
});
