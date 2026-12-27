import {Component} from '@angular/core';
import {AppMenuComponent} from '../layout-menu/app.menu.component';

@Component({
  selector: 'app-sidebar',
  imports: [AppMenuComponent],
  templateUrl: './app.sidebar.component.html'
})
export class AppSidebarComponent {}
