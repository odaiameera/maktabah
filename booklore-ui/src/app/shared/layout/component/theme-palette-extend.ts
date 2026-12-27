import {AppState} from '../../model/app-state.model';

type ColorScale = Record<number, string>;

// The app uses low surface numbers for text and high ones for backgrounds.
// Keep the same token roles in all three modes, including the light scheme.
export const SURFACES = {
  light: {
    0: '#24231f', 50: '#282723', 100: '#33332e', 200: '#44443f', 300: '#55554e', 400: '#686861',
    500: '#88877f', 600: '#b8b7ae', 700: '#deded6', 800: '#eeede7', 900: '#fffefa', 950: '#faf9f5'
  },
  midnight: {
    0: '#f4f6fb', 50: '#eef2f8', 100: '#e1e6ef', 200: '#ced6e2', 300: '#b8c2d1', 400: '#9daabf',
    500: '#77879f', 600: '#4d5e75', 700: '#2e3c50', 800: '#202e40', 900: '#141f2f', 950: '#0a111c'
  },
  black: {
    0: '#fafafa', 50: '#eeeef0', 100: '#e3e3e6', 200: '#d3d3d6', 300: '#bdbdc2', 400: '#a0a0a7',
    500: '#76767e', 600: '#545458', 700: '#323235', 800: '#232325', 900: '#141415', 950: '#000000'
  }
};

export type Surface = keyof typeof SURFACES;

// Matched tones for use as ink on Light, and as lettering on a dark cover.
// The 400 token always represents the actual color of a swatch on screen.
const INKS = {
  parchment: ['#73572f', '#dfcda8'],
  brass: ['#805d1c', '#d2ae6c'],
  walnut: ['#694538', '#bf977e'],
  terracotta: ['#94482e', '#da9273'],
  oxblood: ['#832f42', '#d88590'],
  olive: ['#5b612f', '#b6ba88'],
  forest: ['#27523f', '#8db7a0'],
  verdigris: ['#24615f', '#79b8b5'],
  inkBlue: ['#305674', '#8faece'],
  indigo: ['#424778', '#a2a9d8'],
  plum: ['#6c4269', '#c4a0c4']
} as const;

export const PRIMARY_NAMES = ['noir', ...Object.keys(INKS)] as Primary[];
export type Primary = 'noir' | keyof typeof INKS;
export type LibraryTheme = AppState & {primary: Primary; surface: Surface};

const previousColors: Record<string, Primary> = {
  emerald: 'forest', green: 'forest', lime: 'olive', orange: 'terracotta', amber: 'brass', yellow: 'brass',
  teal: 'verdigris', cyan: 'verdigris', sky: 'inkBlue', blue: 'inkBlue', violet: 'indigo', purple: 'plum',
  fuchsia: 'plum', pink: 'oxblood', rose: 'oxblood', red: 'oxblood', coralSunset: 'terracotta',
  roseBlush: 'oxblood', melonBlush: 'terracotta', cottonCandy: 'plum', apricotSunrise: 'terracotta',
  antiqueBronze: 'walnut', butteryYellow: 'brass', vanillaCream: 'parchment', citrusMint: 'olive',
  freshMint: 'verdigris', sagePearl: 'forest', skyBlue: 'inkBlue', periwinkleCream: 'indigo',
  pastelRoyalBlue: 'inkBlue', lavenderDream: 'plum', dustyNeutral: 'walnut'
};

export function libraryTheme(state?: AppState | null): LibraryTheme {
  const saved = state?.primary ?? '';
  const primary = PRIMARY_NAMES.find(name => name === saved)
    ?? (Object.hasOwn(previousColors, saved) ? previousColors[saved] : 'forest');
  const surface = state?.surface ?? 'light';
  if (surface === 'light' || surface === 'paper') return {preset: 'Aura', primary, surface: 'light'};
  const blue = ['midnight', 'midnight-blue', 'slate', 'steel', 'light-slate', 'ocean'].includes(surface);
  return {preset: 'Aura', primary, surface: blue ? 'midnight' : 'black'};
}

export function accent(name: Primary, surface: Surface): string {
  if (name === 'noir') return SURFACES[surface][50];
  return INKS[name][surface === 'light' ? 0 : 1];
}

export function primaryScale(name: Primary, surface: Surface): ColorScale {
  const color = accent(name, surface);
  const light = surface === 'light';
  const shade = (amount: number) => `color-mix(in srgb, ${color}, ${light ? 'black' : 'white'} ${amount}%)`;
  const tint = (amount: number) => `color-mix(in srgb, ${color}, ${light ? 'white' : 'black'} ${amount}%)`;
  return {
    50: shade(80), 100: shade(60), 200: shade(38), 300: shade(20), 400: color, 500: tint(14),
    600: tint(28), 700: tint(44), 800: tint(65), 900: tint(82), 950: tint(91)
  };
}
