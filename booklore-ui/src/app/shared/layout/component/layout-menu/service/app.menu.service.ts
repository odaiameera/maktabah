import { Injectable } from '@angular/core';
import {NavigationBehaviorOptions, UrlTree} from '@angular/router';
import { Subject } from 'rxjs';
import { MenuChangeEvent } from '../../../api/menuchangeevent';

@Injectable({
    providedIn: 'root'
})
export class MenuService {
    readonly navigationRequested = new Subject<{url: UrlTree, extras: NavigationBehaviorOptions}>();

    private menuSource = new Subject<MenuChangeEvent>();
    private resetSource = new Subject();

    menuSource$ = this.menuSource.asObservable();
    resetSource$ = this.resetSource.asObservable();

    onMenuStateChange(event: MenuChangeEvent) {
        this.menuSource.next(event);
    }

    reset() {
        this.resetSource.next(true);
    }
}
