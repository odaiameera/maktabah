import {TestBed} from '@angular/core/testing';
import {DynamicDialogRef} from 'primeng/dynamicdialog';
import {BehaviorSubject, of} from 'rxjs';
import {beforeEach, describe, expect, it, vi} from 'vitest';
import {MagicShelfService} from '../../../magic-shelf/service/magic-shelf.service';
import {DashboardConfig, DEFAULT_DASHBOARD_CONFIG, ScrollerType} from '../../models/dashboard-config.model';
import {DashboardConfigService} from '../../services/dashboard-config.service';
import {DashboardSettingsComponent} from './dashboard-settings.component';

describe('DashboardSettingsComponent', () => {
  let editor: DashboardSettingsComponent;
  let config$: BehaviorSubject<DashboardConfig>;
  const saveConfig = vi.fn<(config: DashboardConfig) => void>();
  const close = vi.fn();

  beforeEach(() => {
    saveConfig.mockClear();
    close.mockClear();
    config$ = new BehaviorSubject(structuredClone(DEFAULT_DASHBOARD_CONFIG));
    TestBed.configureTestingModule({
      providers: [
        {provide: DashboardConfigService, useValue: {config$, saveConfig}},
        {provide: DynamicDialogRef, useValue: {close}},
        {provide: MagicShelfService, useValue: {shelvesState$: of({shelves: [{id: 42, name: 'Short reads'}]})}}
      ]
    });
    editor = TestBed.runInInjectionContext(() => new DashboardSettingsComponent());
    editor.ngOnInit();
  });

  it('keeps unsaved changes local even if the configuration refreshes', () => {
    editor.config.scrollers[0].enabled = false;
    expect(config$.value.scrollers[0].enabled).toBe(true);
    config$.next(structuredClone(DEFAULT_DASHBOARD_CONFIG));
    expect(editor.config.scrollers[0].enabled).toBe(false);
    editor.cancel();
    expect(saveConfig).not.toHaveBeenCalled();
    expect(close).toHaveBeenCalledOnce();
  });

  it('stages an independent copy of the defaults until Save', () => {
    editor.removeScroller(0);
    editor.resetToDefault();
    expect(editor.config).toEqual(DEFAULT_DASHBOARD_CONFIG);
    expect(editor.config.scrollers[0]).not.toBe(DEFAULT_DASHBOARD_CONFIG.scrollers[0]);
    expect(saveConfig).not.toHaveBeenCalled();
    expect(close).not.toHaveBeenCalled();
    editor.save();
    expect(saveConfig).toHaveBeenCalledExactlyOnceWith(DEFAULT_DASHBOARD_CONFIG);
    expect(close).toHaveBeenCalledOnce();
  });

  it('expands a newly added section and enforces the five-section limit', () => {
    editor.addScroller();
    const sections = editor.config.scrollers;
    expect(editor.expandedId).toBe(sections[4].id);
    expect(new Set(sections.map(section => section.id)).size).toBe(5);
    editor.addScroller();
    expect(editor.config.scrollers).toHaveLength(5);
  });

  it('renumbers remaining sections and keeps the last section', () => {
    editor.removeScroller(1);
    expect(editor.config.scrollers.map(section => section.order)).toEqual([1, 2, 3]);
    for (let i = 0; i < 3; i++) editor.removeScroller(0);
    expect(editor.config.scrollers).toHaveLength(1);
    expect(editor.config.scrollers[0].order).toBe(1);
  });

  it('moves a section across several positions and ignores moves beyond either end', () => {
    const [first, second, third, fourth] = editor.config.scrollers;
    editor.move(0, 2);
    editor.move(0, -1);
    editor.move(3, 4);
    expect(editor.config.scrollers).toEqual([second, third, first, fourth]);
    expect(editor.config.scrollers.map(section => section.order)).toEqual([1, 2, 3, 4]);
    expect(saveConfig).not.toHaveBeenCalled();
  });

  it('reorders by keyboard without scrolling the page or swallowing Tab', () => {
    const first = editor.config.scrollers[0];
    const down = new KeyboardEvent('keydown', {key: 'ArrowDown', cancelable: true});
    const tab = new KeyboardEvent('keydown', {key: 'Tab', cancelable: true});
    editor.moveByKey(down, 0);
    editor.moveByKey(tab, 1);
    expect(down.defaultPrevented).toBe(true);
    expect(tab.defaultPrevented).toBe(false);
    expect(editor.config.scrollers[1]).toBe(first);
    expect(first.order).toBe(2);
  });

  it('requires a magic shelf before saving its name and book limit', () => {
    const section = editor.config.scrollers[0];
    section.type = ScrollerType.MAGIC_SHELF;
    editor.onScrollerTypeChange(section);
    section.magicShelfId = undefined;
    editor.save();
    expect(saveConfig).not.toHaveBeenCalled();
    expect(close).not.toHaveBeenCalled();

    section.magicShelfId = 42;
    section.maxItems = 12;
    editor.save();
    expect(saveConfig).toHaveBeenCalledOnce();
    expect(saveConfig.mock.calls[0][0].scrollers[0]).toMatchObject({title: 'Short reads', magicShelfId: 42, maxItems: 12});
    expect(close).toHaveBeenCalledOnce();
  });

  it('clears shelf-specific sorting when switching to a built-in section', () => {
    const section = editor.config.scrollers[0];
    Object.assign(section, {magicShelfId: 42, sortField: 'title', sortDirection: 'desc'});
    section.type = ScrollerType.RANDOM;
    editor.onScrollerTypeChange(section);
    expect(section.magicShelfId).toBeUndefined();
    expect(section.sortField).toBeUndefined();
    expect(section.sortDirection).toBeUndefined();
  });
});
