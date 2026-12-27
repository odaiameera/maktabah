import {TestBed} from '@angular/core/testing';
import {TranslocoService} from '@jsverse/transloco';
import {MessageService} from 'primeng/api';
import {of} from 'rxjs';
import {describe, expect, it, vi} from 'vitest';
import {LibraryService} from '../../../book/service/library.service';
import {ShelfService} from '../../../book/service/shelf.service';
import {MagicShelfService} from '../../../magic-shelf/service/magic-shelf.service';
import {UserService} from '../../user-management/user.service';
import {ViewPreferencesComponent} from './view-preferences.component';

describe('View preference overrides', () => {
  function setup() {
    const user = {id: 42, userSettings: {entityViewPreferences: {global: {}, overrides: []}}};
    const updateUserSetting = vi.fn();
    const libraries = [{id: 1, name: 'Books'}, {id: 2, name: 'Comics'}];
    const shelves = [{id: 1, name: 'Favorites'}];
    TestBed.configureTestingModule({
      providers: [
        {provide: UserService, useValue: {userState$: of({loaded: true, user}), updateUserSetting}},
        {provide: LibraryService, useValue: {libraryState$: of({loaded: true, libraries})}},
        {provide: ShelfService, useValue: {shelfState$: of({loaded: true, shelves})}},
        {provide: MagicShelfService, useValue: {shelvesState$: of({loaded: true, shelves: []})}},
        {provide: TranslocoService, useValue: {langChanges$: of('en'), translate: (key: string) => key}},
        MessageService
      ]
    }).overrideComponent(ViewPreferencesComponent, {set: {template: '', imports: []}});
    const fixture = TestBed.createComponent(ViewPreferencesComponent);
    fixture.detectChanges();
    return {panel: fixture.componentInstance, updateUserSetting};
  }

  it('replaces the previous ID on type change and saves overlapping IDs separately', () => {
    const {panel, updateUserSetting} = setup();
    panel.addOverride();
    panel.addOverride();
    panel.changeOverrideType(1, 'SHELF');
    expect(panel.overrides[1]).toMatchObject({entityType: 'SHELF', entityId: 1});
    expect(updateUserSetting).not.toHaveBeenCalled();
    panel.saveSettings();
    expect(updateUserSetting).toHaveBeenCalledWith(42, 'entityViewPreferences', expect.objectContaining({
      overrides: [
        expect.objectContaining({entityType: 'LIBRARY', entityId: 1}),
        expect.objectContaining({entityType: 'SHELF', entityId: 1})
      ]
    }));
  });

  it('prevents duplicate and empty selections and frees an entity after removal', () => {
    const {panel} = setup();
    panel.addOverride();
    panel.addOverride();
    panel.addOverride();
    expect(panel.nextOverride).toBeUndefined();
    expect(panel.getAvailableEntities('LIBRARY', 0).map(option => option.value)).toEqual([1]);
    expect(panel.getOverrideTypes(0).filter(type => type.disabled).map(type => type.value))
      .toEqual(['SHELF', 'MAGIC_SHELF']);
    panel.changeOverrideType(0, 'SHELF');
    expect(panel.overrides[0]).toMatchObject({entityType: 'LIBRARY', entityId: 1});
    panel.removeOverride(2);
    expect(panel.nextOverride).toEqual({entityType: 'SHELF', entityId: 1});
  });
});
