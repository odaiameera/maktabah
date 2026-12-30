import {Component, ElementRef, HostListener, inject, input, signal} from '@angular/core';
import {ReaderIconComponent} from '../ebook-reader/shared/icon.component';
import {PdfListeningService} from './pdf-listening.service';

@Component({
  selector: 'app-pdf-listening-player',
  standalone: true,
  imports: [ReaderIconComponent],
  templateUrl: './pdf-listening-player.component.html',
  styleUrl: './pdf-listening-player.component.scss'
})
export class PdfListeningPlayerComponent {
  readonly viewPage = input.required<number>();
  protected readonly audio = inject(PdfListeningService);
  protected readonly tts = this.audio.tts;
  protected readonly options = signal(false);
  protected readonly languages = [{code: 'en', name: 'English'}, {code: 'ar', name: 'Arabic'}] as const;
  private readonly host = inject(ElementRef<HTMLElement>);

  protected changeSpeed(): void {
    if (this.audio.engine() === 'device') return this.tts.cycleRate();
    const rates = [1, 1.15, 1.25, 1.5, 0.9];
    this.audio.rate.update(rate => rates[(rates.indexOf(rate) + 1) % rates.length]);
  }

  protected moveTo(page: number): void {
    this.options.set(false);
    this.audio.readHere(page);
  }

  @HostListener('document:pointerdown', ['$event'])
  protected onOutside(event: PointerEvent): void {
    if (!this.host.nativeElement.contains(event.target as Node)) this.options.set(false);
  }

  @HostListener('keydown.escape', ['$event'])
  protected close(event: Event): void {
    event.stopPropagation();
    if (this.options()) this.options.set(false);
    else this.audio.stop();
  }
}
