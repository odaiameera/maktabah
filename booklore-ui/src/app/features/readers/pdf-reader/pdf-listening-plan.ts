interface PdfLine {text: string; x: number; y: number; height: number; width: number; direction?: string}
export interface ListeningPlan {paragraphs: string[][]; fingerprint: string}

const codeLine = /^(?:def |class |for .+ in |if .+:|while .+:|from \S+ import |import |print\s*\(|>>> |\w+\s*=)/u;
const listItem = /^(?:[•‣▪*-]|\d+[.)])\s/u;
const arabic = /\p{Script=Arabic}/u;

// Keep a long paragraph as one navigation target, even when it needs multiple requests.
function splitLongParagraph(text: string): string[] {
  const parts: string[] = [];
  while (text.length > 900) {
    const head = text.slice(0, 900);
    const boundary = Array.from(head.matchAll(/[.!?؟۔](?=\s)|\n/gu)).at(-1);
    let cut = boundary && boundary.index > 350 ? boundary.index + 1 : head.lastIndexOf(' ');
    if (cut < 1) cut = /[\uD800-\uDBFF]$/.test(head) ? 899 : 900;
    if (text.slice(0, cut).trim()) parts.push(text.slice(0, cut).trimEnd());
    text = text.slice(cut).replace(/^(?:\n| +)/, '');
  }
  if (text.trim()) parts.push(text);
  return parts;
}

/** PDF.js line breaks are visual. Infer paragraphs from baseline gaps, indentation and lists. */
export function listeningPlan(lines: PdfLine[]): ListeningPlan {
  const paragraphs: string[][] = [];
  let previous: PdfLine | undefined;
  let block = '';
  let code = false;
  let left = 0;
  const flush = () => {
    const parts = splitLongParagraph(block.replace(/\u00ad/g, ''));
    if (parts.length) paragraphs.push(parts);
    block = '';
    code = false;
  };
  for (const line of lines) {
    const text = line.text.trim();
    if (!text) {
      flush();
      previous = undefined;
      continue;
    }
    const size = Math.max(1, line.height, previous?.height ?? 0);
    const gap = previous ? line.y - previous.y : 0;
    const startsCode = codeLine.test(text);
    const indented = previous && line.x - previous.x > size * .85 && line.direction !== 'rtl';
    const ended = previous && /[.!?؟۔:][”'»)]?$/u.test(previous.text.trim());
    if (previous && (gap > size * 1.65 || gap < -size || listItem.test(text)
      || (!code && (startsCode || (ended && indented) || arabic.test(previous.text) !== arabic.test(text)))
      || (code && line.x <= left + 1 && !startsCode && ended))) flush();
    if (!block) {
      left = line.x;
      code = startsCode;
      block = text;
    } else if (code) {
      const spaces = Math.min(64, Math.max(0, Math.round((line.x - left) / (size * .55))));
      block += '\n' + ' '.repeat(spaces) + text;
    } else {
      const joinWord = /[\p{L}\p{M}][\u00ad-]$/u.test(block) && /^\p{L}/u.test(text);
      block += (joinWord ? '' : ' ') + text;
    }
    previous = line;
  }
  flush();
  // Non-security change detector: a replaced page must not resume at an unrelated offset.
  let hash = 2166136261;
  for (const c of JSON.stringify(paragraphs)) hash = Math.imul(hash ^ c.codePointAt(0)!, 16777619);
  return {paragraphs, fingerprint: (hash >>> 0).toString(16).padStart(8, '0')};
}
