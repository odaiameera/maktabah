import {describe, expect, it} from 'vitest';
import {pdfSelection, pdfTextRange} from './pdf-text-anchor';

describe('PDF study highlights', () => {
  it('restores a repeated quote after PDF.js rebuilds the text spans', () => {
    const stage = document.createElement('div');
    stage.innerHTML = '<div data-page-number="3"><div class="textLayer"><span>كتاب</span><span>كتاب</span></div></div>';
    const layer = stage.querySelector('.textLayer')!;
    const range = document.createRange();
    range.selectNodeContents(layer.lastChild!.firstChild!);
    const saved = pdfSelection(stage, range)!;
    expect(saved.page).toBe(3);
    layer.innerHTML = '<span>كتابكت</span><span>اب</span>';
    const anchor = `pdf:page:3#r${saved.start}-${saved.end}-123`;
    const restored = pdfTextRange(layer, anchor, 'كتاب')!;
    expect(restored.startOffset).toBe(4);
    expect(restored.toString()).toBe('كتاب');
    expect(pdfTextRange(layer, 'pdf:page:3#123', 'كتاب')).toBeNull();
    expect(pdfTextRange(layer, 'pdf:page:3#123', 'كتابكت')?.toString()).toBe('كتابكت');
  });

  it('ignores toolbar text and selections crossing page boundaries', () => {
    const stage = document.createElement('div');
    stage.innerHTML = '<button>toolbar</button><div data-page-number="1"><div class="textLayer">one</div></div><div>outside</div>';
    const range = document.createRange();
    range.selectNodeContents(stage.firstChild!.firstChild!);
    expect(pdfSelection(stage, range)).toBeNull();
    range.setStart(stage.querySelector('.textLayer')!.firstChild!, 0);
    range.setEnd(stage.lastChild!.firstChild!, 2);
    expect(pdfSelection(stage, range)).toBeNull();
  });
});
