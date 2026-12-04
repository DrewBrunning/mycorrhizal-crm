// Address display by the shared per-country layout (#3203/#3204). Display only:
// stored values are never rewritten. Template semantics are defined in
// shared/address-formats.schema.json; the Android renderer implements the same.
import formats from '../generated/address-formats.json';
import { countryCodeForName } from './countries';

export interface LayoutAddress {
  street: string;
  pobox?: string;
  apartment?: string;
  floor?: string;
  city: string;
  region: string;
  postal: string;
  country: string;
  countryCode?: string;
}

interface Entry {
  lines: readonly string[];
}

const COUNTRIES = formats.countries as Record<string, Entry>;
const FIELD_RE = /\{(street|pobox|apartment|floor|city|region|postal|country)\}/g;

function entryFor(addr: LayoutAddress, lang: string): { entry: Entry; isDefault: boolean } {
  const byCode = COUNTRIES[(addr.countryCode ?? '').trim().toUpperCase()];
  if (byCode) return { entry: byCode, isDefault: false };
  const byName = COUNTRIES[countryCodeForName(addr.country ?? '', lang)];
  if (byName) return { entry: byName, isDefault: false };
  return { entry: formats.default, isDefault: true };
}

function field(addr: LayoutAddress, name: string): string {
  return ((addr as unknown as Record<string, string | undefined>)[name] ?? '').trim();
}

// Renders one template. Empty placeholders vanish; of the literal run between
// two kept placeholders only the first run that followed the earlier one is
// kept; a leading/trailing literal is kept only beside a non-empty placeholder.
function renderLine(template: string, addr: LayoutAddress): string {
  const parts: { ph?: string; lit?: string }[] = [];
  let last = 0;
  for (const m of template.matchAll(FIELD_RE)) {
    if (m.index > last) parts.push({ lit: template.slice(last, m.index) });
    parts.push({ ph: m[1] });
    last = m.index + m[0].length;
  }
  if (last < template.length) parts.push({ lit: template.slice(last) });

  const kept: number[] = [];
  parts.forEach((p, i) => {
    if (p.ph && field(addr, p.ph)) kept.push(i);
  });
  if (kept.length === 0) return '';

  const litAt = (i: number) => parts[i]?.lit ?? '';
  const firstPh = parts.findIndex((p) => p.ph);
  const lastPh = parts.length - 1 - [...parts].reverse().findIndex((p) => p.ph);
  let out = kept[0] === firstPh ? litAt(firstPh - 1) : '';
  kept.forEach((idx, n) => {
    out += field(addr, parts[idx].ph as string);
    if (n < kept.length - 1) {
      // First literal run after this placeholder, even if empty ones sit between.
      let j = idx + 1;
      while (j < kept[n + 1] && parts[j].ph) j++;
      out += j < kept[n + 1] ? litAt(j) : '';
    } else if (idx === lastPh) {
      out += litAt(idx + 1);
    }
  });
  return out;
}

export function formatAddressLines(addr: LayoutAddress, lang: string): string[] {
  const { entry, isDefault } = entryFor(addr, lang);
  const lines = [...entry.lines];
  if (!isDefault && !lines.some((l) => l.includes('{pobox}'))) {
    const at = lines.findIndex((l) => l.includes('{street}'));
    if (at >= 0) lines.splice(at + 1, 0, '{pobox}', '{apartment}', '{floor}');
  }
  return lines.map((l) => renderLine(l, addr)).filter((l) => l !== '');
}

// One-line form for list rows and the copy button.
export function formatAddressDisplay(addr: LayoutAddress, lang: string): string {
  return formatAddressLines(addr, lang).join(', ');
}
