import {describe, expect, it} from 'vitest';
import {listeningPlan} from './pdf-listening-plan';

const line = (text: string, y: number, x = 20) => ({text, x, y, height: 12, width: 200});

describe('PDF listening paragraphs', () => {
  it('never sends paragraphs made up of only soft hyphens', () => {
    const p = listeningPlan([line('\u00ad\u00ad', 0), line('Read this.', 30)]);
    expect(p.paragraphs).toEqual([['Read this.']]);
  });

  it('joins wrapped lines but keeps real paragraph gaps and code indentation', () => {
    const plan = listeningPlan([
      line('One sentence', 0), line('on two lines. Another.', 15),
      line('Another paragraph.', 40), line('for i in range(3):', 67), line('print(i)', 81, 46)
    ]);
    expect(plan.paragraphs).toEqual([
      ['One sentence on two lines. Another.'], ['Another paragraph.'], ['for i in range(3):\n    print(i)']
    ]);
  });

  it('separates lists and language boundaries, bounds long requests and does not split a surrogate pair', () => {
    const long = 'x'.repeat(899) + '😀' + 'y'.repeat(220);
    const p = listeningPlan([line('Intro', 0), line('كتاب', 15), line('• One', 30), line('• Two', 45), line(long, 90)]);
    expect(p.paragraphs.slice(0, 4)).toEqual([['Intro'], ['كتاب'], ['• One'], ['• Two']]);
    const last = p.paragraphs.at(-1)!;
    expect(last.join('')).toBe(long);
    expect(last.every(s => s.length <= 900 && !/[\uD800-\uDBFF]$/.test(s))).toBe(true);
  });
});
