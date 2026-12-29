import {Annotation, AnnotationStyle} from '../../../shared/service/annotation.service';

// Offsets are relative to PDF.js text, not pixels or individual spans (both change on zoom).
export function pdfSelection(stage: HTMLElement, range: Range) {
  const layer = range.startContainer.parentElement?.closest('.textLayer');
  const page = Number(layer?.closest('[data-page-number]')?.getAttribute('data-page-number'));
  if (!layer || !stage.contains(layer) || !layer.contains(range.endContainer) || !page) return null;
  const prefix = document.createRange();
  prefix.selectNodeContents(layer);
  prefix.setEnd(range.startContainer, range.startOffset);
  const start = prefix.toString().length;
  return {page, start, end: start + range.toString().length, range: range.cloneRange()};
}

export function pdfTextRange(layer: Element, anchor: string, quote: string): Range | null {
  const text = layer.textContent || '';
  const offsets = /#r(\d+)-(\d+)-/.exec(anchor);
  let start = offsets ? Number(offsets[1]) : -1;
  let end = offsets ? Number(offsets[2]) : -1;
  const compact = (value: string) => value.replace(/\s+/g, '');
  if (!quote || !compact(quote)) return null;
  if (start < 0 || end > text.length || compact(text.slice(start, end)) !== compact(quote)) {
    // Legacy annotations have only a timestamp. Never guess which duplicate was selected.
    start = text.indexOf(quote);
    if (start < 0 || start !== text.lastIndexOf(quote)) return null;
    end = start + quote.length;
  }
  const nodes = document.createTreeWalker(layer, NodeFilter.SHOW_TEXT);
  const result = document.createRange();
  let offset = 0;
  for (let node = nodes.nextNode(); node; node = nodes.nextNode()) {
    const next = offset + (node.textContent?.length ?? 0);
    if (start >= offset && start < next) result.setStart(node, start - offset);
    if (end <= next) {
      result.setEnd(node, end - offset);
      return result;
    }
    offset = next;
  }
  return null;
}

// Custom highlights leave PDF.js text nodes and its native annotation storage untouched.
export class PdfStudyHighlights {
  private readonly names = new Set<string>();

  clear(): void {
    for (const name of this.names) CSS.highlights.delete(name);
    this.names.clear();
  }

  paint(stage: HTMLElement, annotations: Annotation[], preview?: {range: Range; style: AnnotationStyle; color: string}): void {
    if (typeof Highlight === 'undefined' || !CSS.highlights) return;
    this.clear();
    const add = (range: Range, style: AnnotationStyle, color: string) => {
      const name = `maktabah-${style}-${color.slice(1).toLowerCase()}`;
      if (!this.names.has(name)) {
        this.names.add(name);
        CSS.highlights.set(name, new Highlight());
      }
      CSS.highlights.get(name)?.add(range);
    };
    for (const mark of annotations) {
      const page = /^pdf:page:(\d+)(?:#|$)/.exec(mark.cfi)?.[1];
      if (!page) continue;
      const layer = stage.querySelector(`[data-page-number="${page}"] .textLayer`);
      if (!layer) continue;
      const range = pdfTextRange(layer, mark.cfi, mark.text);
      if (range) add(range, mark.style || 'highlight', mark.color || '#FACC15');
    }
    if (preview) add(preview.range, preview.style, preview.color);
  }
}
