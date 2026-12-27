import {describe, expect, it} from 'vitest';
import {accent, libraryTheme, PRIMARY_NAMES, primaryScale, SURFACES, Surface} from './theme-palette-extend';

function luminance(hex: string): number {
  const [r, g, b] = [1, 3, 5].map(i => {
    const n = parseInt(hex.slice(i, i + 2), 16) / 255;
    return n <= 0.04045 ? n / 12.92 : ((n + 0.055) / 1.055) ** 2.4;
  });
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

describe('Library color themes', () => {
  it('migrates the previous surface and accent names and retains updated choices', () => {
    expect(libraryTheme({surface: 'carbon', primary: 'noir'})).toMatchObject({surface: 'black', primary: 'noir'});
    expect(libraryTheme({surface: 'midnight-blue', primary: 'lime'})).toMatchObject({surface: 'midnight', primary: 'olive'});
    expect(libraryTheme({surface: 'paper', primary: 'green'})).toMatchObject({surface: 'light', primary: 'forest'});
    expect(libraryTheme({primary: 'unknown'})).toEqual(libraryTheme());
  });

  it.each(Object.keys(SURFACES) as Surface[])('shows the actual accent with readable contrast on %s', surface => {
    for (const primary of PRIMARY_NAMES) {
      expect(libraryTheme({primary, surface})).toMatchObject({primary, surface});
      const ink = accent(primary, surface);
      expect(primaryScale(primary, surface)[400]).toBe(ink);
      const a = luminance(ink);
      for (const background of [SURFACES[surface][900], SURFACES[surface][950]]) {
        const b = luminance(background);
        expect((Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05), primary).toBeGreaterThanOrEqual(4.5);
      }
    }
  });
});
