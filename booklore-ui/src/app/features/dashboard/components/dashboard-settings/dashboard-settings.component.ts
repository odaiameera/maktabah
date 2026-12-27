import {afterNextRender, Component, ElementRef, inject, Injector, OnInit, viewChild} from '@angular/core';
import {CdkDrag, CdkDragHandle, CdkDropList, moveItemInArray} from '@angular/cdk/drag-drop';
import {toSignal} from '@angular/core/rxjs-interop';
import {FormsModule} from '@angular/forms';
import {TranslocoDirective, TranslocoPipe} from '@jsverse/transloco';
import {DynamicDialogRef} from 'primeng/dynamicdialog';
import {take} from 'rxjs';
import {DashboardConfig, DEFAULT_DASHBOARD_CONFIG, DEFAULT_MAX_ITEMS, ScrollerConfig, ScrollerType} from '../../models/dashboard-config.model';
import {DashboardConfigService} from '../../services/dashboard-config.service';
import {MagicShelfService} from '../../../magic-shelf/service/magic-shelf.service';

export const MAX_SCROLLERS = 5;
export const MIN_ITEMS = 10;
export const MAX_ITEMS = 20;

@Component({
  selector: 'app-dashboard-settings',
  imports: [CdkDropList, CdkDrag, CdkDragHandle, FormsModule, TranslocoDirective, TranslocoPipe],
  templateUrl: './dashboard-settings.component.html',
  styleUrls: ['./dashboard-settings.component.scss']
})
export class DashboardSettingsComponent implements OnInit {
  private readonly injector = inject(Injector);
  private readonly list = viewChild<ElementRef<HTMLElement>>('sectionList');
  private readonly configService = inject(DashboardConfigService);
  private readonly dialogRef = inject(DynamicDialogRef);
  readonly shelfState = toSignal(inject(MagicShelfService).shelvesState$);
  readonly maxSections = MAX_SCROLLERS;
  readonly limits = Array.from({length: MAX_ITEMS - MIN_ITEMS + 1}, (_, i) => i + MIN_ITEMS);
  readonly types = Object.values(ScrollerType);
  readonly icons: Record<ScrollerType, string> = {
    lastRead: 'pi-book', lastListened: 'pi-headphones', latestAdded: 'pi-history',
    random: 'pi-compass', magicShelf: 'pi-sparkles'
  };
  readonly sortFields = [
    'title', 'fileName', 'filePath', 'addedOn', 'author', 'authorSurnameVorname', 'seriesName',
    'seriesNumber', 'personalRating', 'publisher', 'publishedDate', 'lastReadTime', 'readStatus',
    'dateFinished', 'readingProgress', 'bookType', 'pageCount'
  ];

  config!: DashboardConfig;
  expandedId: string | null = null;

  ngOnInit(): void {
    // All changes, including a reset, belong to the draft until Save.
    this.configService.config$.pipe(take(1)).subscribe(config => {
      this.config = structuredClone(config);
      this.config.scrollers.sort((a, b) => a.order - b.order);
    });
  }

  get missingShelf(): boolean {
    return this.config.scrollers.some(s => s.type === ScrollerType.MAGIC_SHELF && !s.magicShelfId);
  }

  shelfName(scroller: ScrollerConfig): string | undefined {
    return this.shelfState()?.shelves?.find(shelf => shelf.id === scroller.magicShelfId)?.name;
  }

  getScrollerTitle(scroller: ScrollerConfig): string {
    if (scroller.type === ScrollerType.MAGIC_SHELF && scroller.magicShelfId) {
      return this.shelfName(scroller) || 'dashboard.scroller.magicShelf';
    }

    switch (scroller.type) {
      case ScrollerType.LAST_READ:
        return 'dashboard.scroller.continueReading';
      case ScrollerType.LAST_LISTENED:
        return 'dashboard.scroller.continueListening';
      case ScrollerType.LATEST_ADDED:
        return 'dashboard.scroller.recentlyAdded';
      case ScrollerType.RANDOM:
        return 'dashboard.scroller.discoverNew';
      default:
        return 'dashboard.scroller.default';
    }
  }

  addScroller(): void {
    const sections = this.config.scrollers;
    if (sections.length >= MAX_SCROLLERS) return;
    const id = String(1 + Math.max(0, ...sections.map(s => Number(s.id) || 0)));
    const type = this.types.find(t => !sections.some(s => s.type === t)
      && (t !== ScrollerType.MAGIC_SHELF || this.shelfState()?.shelves?.length)) ?? ScrollerType.LATEST_ADDED;
    const section = {id, type, title: '', enabled: true, order: sections.length + 1, maxItems: DEFAULT_MAX_ITEMS};
    this.onScrollerTypeChange(section);
    sections.push(section);
    this.expandedId = id;
    this.revealExpanded(true);
  }

  toggleSection(id: string): void {
    this.expandedId = this.expandedId === id ? null : id;
    if (this.expandedId) this.revealExpanded();
  }

  // On short desktop windows the final row can grow below the scroll area.
  private revealExpanded(focusType = false): void {
    afterNextRender(async () => {
      const row = this.list()?.nativeElement.querySelector<HTMLElement>('.is-expanded');
      if (!row) return;
      const transitions = row.querySelector('.details')?.getAnimations() ?? [];
      await Promise.allSettled(transitions.map(animation => animation.finished));
      if (!row.isConnected || !row.classList.contains('is-expanded')) return;
      if (focusType) row.querySelector('select')?.focus({preventScroll: true});
      row.scrollIntoView({block: 'nearest'});
    }, {injector: this.injector});
  }

  removeScroller(index: number): void {
    if (this.config.scrollers.length <= 1) return;
    this.config.scrollers.splice(index, 1);
    this.expandedId = null;
    this.updateOrder();
  }

  onScrollerTypeChange(scroller: ScrollerConfig): void {
    if (scroller.type === ScrollerType.MAGIC_SHELF) {
      scroller.magicShelfId = this.shelfState()?.shelves?.[0]?.id ?? undefined;
      scroller.sortField = 'title';
      scroller.sortDirection = 'asc';
      if (this.expandedId === scroller.id) this.revealExpanded();
    } else {
      delete scroller.magicShelfId;
      delete scroller.sortField;
      delete scroller.sortDirection;
    }
  }

  move(from: number, to: number): void {
    const sections = this.config.scrollers;
    if (from === to || Math.min(from, to) < 0 || Math.max(from, to) >= sections.length) return;
    moveItemInArray(sections, from, to);
    this.updateOrder();
  }

  moveByKey(event: KeyboardEvent, index: number): void {
    if (event.key !== 'ArrowUp' && event.key !== 'ArrowDown') return;
    event.preventDefault();
    this.move(index, index + (event.key === 'ArrowUp' ? -1 : 1));
  }

  private updateOrder(): void {
    this.config.scrollers.forEach((section, index) => section.order = index + 1);
  }

  save(): void {
    if (this.missingShelf) return;
    this.config.scrollers.forEach(scroller => scroller.title = this.getScrollerTitle(scroller));
    this.configService.saveConfig(this.config);
    this.dialogRef.close();
  }

  cancel(): void {
    this.dialogRef.close();
  }

  resetToDefault(): void {
    this.config = structuredClone(DEFAULT_DASHBOARD_CONFIG);
    this.expandedId = null;
  }
}
