import {Injectable} from '@angular/core';

@Injectable({providedIn: 'root'})
export class FaviconService {
  private svgTemplate = (color: string) => `
    <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 40 40" fill="${color}" aria-hidden="true">
        <path d="M3 11c6 0 11 2 15 6v18C14 31 9 29 3 29zm34 0c-6 0-11 2-15 6v18c4-4 9-6 15-6z"/>
        <path d="M20 3c-3 3-4 6 0 11 4-5 3-8 0-11ZM7 4c1 5 5 6 9 8C15 7 11 5 7 4Zm26 0c-1 5-5 6-9 8 1-5 5-7 9-8Z"/>
      </svg>
  `;

  private currentUrl?: string;

  updateFavicon(color: string) {
    const svg = this.svgTemplate(color);
    const blob = new Blob([svg], {type: 'image/svg+xml'});
    const url = URL.createObjectURL(blob);

    let favicon = document.querySelector("link[rel*='icon']") as HTMLLinkElement;
    if (!favicon) {
      favicon = document.createElement('link');
      favicon.rel = 'icon';
      document.head.appendChild(favicon);
    }

    favicon.type = 'image/svg+xml';
    favicon.href = url;
    if (this.currentUrl) URL.revokeObjectURL(this.currentUrl);
    this.currentUrl = url;
  }
}
