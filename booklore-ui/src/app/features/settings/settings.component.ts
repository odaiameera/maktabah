import {NgComponentOutlet} from '@angular/common';
import {Component, computed, effect, inject, signal, Type} from '@angular/core';
import {toSignal} from '@angular/core/rxjs-interop';
import {ActivatedRoute, Router, RouterLink} from '@angular/router';
import {User, UserService} from './user-management/user.service';
import {GlobalPreferencesComponent} from './global-preferences/global-preferences.component';
import {UserManagementComponent} from './user-management/user-management.component';
import {AuthenticationSettingsComponent} from '../../core/security/oauth2-management/authentication-settings.component';
import {ViewPreferencesParentComponent} from './view-preferences-parent/view-preferences-parent.component';
import {ReaderPreferences} from './reader-preferences/reader-preferences.component';
import {FileNamingPatternComponent} from './file-naming-pattern/file-naming-pattern.component';
import {TaskManagementComponent} from './task-management/task-management.component';
import {AuditLogsComponent} from './audit-logs/audit-logs.component';
import {OpdsSettings} from './opds-settings/opds-settings';
import {MetadataSettingsComponent} from './metadata-settings/metadata-settings-component';
import {DeviceSettingsComponent} from './device-settings/device-settings-component';
import {LibraryMetadataSettingsComponent} from './library-metadata-settings/library-metadata-settings.component';
import {PageTitleService} from "../../shared/service/page-title.service";
import {EmailV2Component} from './email-v2/email-v2.component';
import {TranslocoService} from '@jsverse/transloco';
import type settingsLabels from '../../../i18n/en/settings.json';

export enum SettingsTab {
  ReaderSettings = 'reader',
  ViewPreferences = 'view',
  DeviceSettings = 'device',
  UserManagement = 'user',
  EmailSettingsV2 = 'email-v2',
  NamingPattern = 'naming-pattern',
  MetadataSettings = 'metadata',
  LibraryMetadataSettings = 'metadata-library',
  ApplicationSettings = 'application',
  AuthenticationSettings = 'authentication',
  OpdsV2 = 'opds',
  Tasks = 'task',
  AuditLogs = 'audit-logs',
}

type SettingsLabels = typeof settingsLabels;

interface SettingsPage {
  tab: SettingsTab;
  label: keyof SettingsLabels['tabs'];
  icon: string;
  component: Type<unknown>;
  permission?: keyof User['permissions'];
}

interface SettingsGroup {
  title: keyof SettingsLabels['nav']['groups'];
  pages: SettingsPage[];
}

const GROUPS: SettingsGroup[] = [
  {
    title: 'preferences',
    pages: [
      {tab: SettingsTab.ReaderSettings, label: 'reader', icon: 'pi-book', component: ReaderPreferences},
      {tab: SettingsTab.ViewPreferences, label: 'view', icon: 'pi-desktop', component: ViewPreferencesParentComponent}
    ]
  },
  {
    title: 'library',
    pages: [
      {tab: SettingsTab.MetadataSettings, label: 'metadata1', icon: 'pi-tags', component: MetadataSettingsComponent, permission: 'canManageMetadataConfig'},
      {tab: SettingsTab.LibraryMetadataSettings, label: 'metadata2', icon: 'pi-database', component: LibraryMetadataSettingsComponent, permission: 'canManageMetadataConfig'},
      {tab: SettingsTab.NamingPattern, label: 'patterns', icon: 'pi-file-edit', component: FileNamingPatternComponent, permission: 'canManageMetadataConfig'}
    ]
  },
  {
    title: 'connections',
    pages: [
      {tab: SettingsTab.EmailSettingsV2, label: 'email', icon: 'pi-envelope', component: EmailV2Component},
      {tab: SettingsTab.OpdsV2, label: 'opds', icon: 'pi-globe', component: OpdsSettings},
      {tab: SettingsTab.DeviceSettings, label: 'devices', icon: 'pi-mobile', component: DeviceSettingsComponent}
    ]
  },
  {
    title: 'administration',
    pages: [
      {tab: SettingsTab.ApplicationSettings, label: 'application', icon: 'pi-cog', component: GlobalPreferencesComponent, permission: 'canManageGlobalPreferences'},
      {tab: SettingsTab.UserManagement, label: 'users', icon: 'pi-users', component: UserManagementComponent, permission: 'admin'},
      {tab: SettingsTab.AuthenticationSettings, label: 'authentication', icon: 'pi-lock', component: AuthenticationSettingsComponent, permission: 'admin'},
      {tab: SettingsTab.Tasks, label: 'tasks', icon: 'pi-list-check', component: TaskManagementComponent, permission: 'canAccessTaskManager'},
      {tab: SettingsTab.AuditLogs, label: 'auditLogs', icon: 'pi-history', component: AuditLogsComponent, permission: 'admin'}
    ]
  }
];

@Component({
  selector: 'app-settings',
  imports: [NgComponentOutlet, RouterLink],
  templateUrl: './settings.component.html',
  styleUrl: './settings.component.scss'
})
export class SettingsComponent {
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly params = toSignal(this.route.queryParamMap, {requireSync: true});
  private readonly userState = toSignal(inject(UserService).userState$);

  protected readonly text = toSignal(inject(TranslocoService).selectTranslateObject<SettingsLabels>('settings'));
  protected readonly query = signal('');

  private readonly groups = computed(() => {
    const permissions = this.userState()?.user?.permissions;
    if (!permissions) return [];
    return GROUPS.map(group => ({
      ...group,
      pages: group.pages.filter(page => !page.permission || permissions.admin || permissions[page.permission])
    })).filter(group => group.pages.length);
  });

  protected readonly pages = computed(() => this.groups().flatMap(group => group.pages));
  protected readonly activeTab = computed(() => {
    const requested = this.params().get('tab');
    return this.pages().find(page => page.tab === requested)?.tab ?? SettingsTab.ReaderSettings;
  });

  protected readonly matches = computed(() => {
    const text = this.text();
    const search = this.query().trim().toLocaleLowerCase();
    if (!text || !search) return this.groups();

    return this.groups().map(group => ({
      ...group,
      pages: group.pages.filter(({label}) => {
        const words = [text.nav.groups[group.title], text.tabs[label], text.nav.keywords[label]];
        return words.join(' ').toLocaleLowerCase().includes(search);
      })
    })).filter(group => group.pages.length);
  });

  constructor() {
    const pageTitle = inject(PageTitleService);
    effect(() => {
      const text = this.text();
      if (text) pageTitle.setPageTitle(text.nav.title);
    });
    effect(() => {
      if (this.pages().length && this.params().get('tab') !== this.activeTab()) {
        this.navigate(this.activeTab(), true);
      }
    });
  }

  protected openFirstMatch(): void {
    const first = this.matches()[0]?.pages[0];
    if (first) this.navigate(first.tab);
  }

  private navigate(tab: SettingsTab, replaceUrl = false): void {
    void this.router.navigate([], {
      relativeTo: this.route,
      queryParams: {tab},
      queryParamsHandling: 'merge',
      replaceUrl
    });
  }
}
