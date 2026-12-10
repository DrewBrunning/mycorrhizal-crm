// Types for check-e2e-routes.mjs. The script is plain ESM so the route-coverage
// guard runs without a build step; the pseudo-locale pass imports loadRoutes so
// both checks read the same App.tsx table (issue #2920).
export const APP_FILE: string;
export const E2E_DIR: string;
export const EXEMPTIONS_FILE: string;
export const SWEEP_SPECS: readonly string[];

export interface SpecSource {
  file: string;
  source: string;
}
export type SpecEntry = string | SpecSource;

export function parseRoutes(appSource: string): string[];
export function loadRoutes(file?: string): string[];
export function routeRegex(routePath: string): RegExp;
export function isMentioned(routePath: string, specSource: string): boolean;
export function isCovered(routePath: string, specSources: SpecEntry[]): boolean;
export function routeCoverage(
  routes: string[],
  specSources: SpecEntry[],
): Record<string, string[]>;
export function checkRoutes(
  routes: string[],
  specSources: SpecEntry[],
  exemptions: Record<string, string>,
): {
  ok: boolean;
  uncovered: string[];
  stale: string[];
  badReasons: string[];
  coverage: Record<string, string[]>;
  sweepOnly: Record<string, string[]>;
};
export function loadSpecSources(dir?: string): SpecSource[];
export function loadExemptions(file?: string): Record<string, string>;
export function run(): number;
