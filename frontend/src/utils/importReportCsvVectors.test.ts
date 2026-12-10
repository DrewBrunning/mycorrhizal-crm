import vectors from '@shared/csv-formula-vectors.json';
import { describe, expect, test } from 'vitest';
import { csvSafeCell, importIssuesToCsv } from './importReportCsv';

// Issue #3473: the web import report consumes the same formula-injection
// vectors as the Go export and the Android report. A divergence here means one
// client emits a cell the other neutralizes.
interface FormulaVector {
  name: string;
  input: string;
  output: string;
}

const sharedVectors = (vectors as { vectors: FormulaVector[] }).vectors;

describe('shared CSV formula vectors', () => {
  test.each(sharedVectors.map((v) => [v.name, v.input, v.output]))(
    '%s: %j is neutralized',
    (_name, input, output) => {
      expect(csvSafeCell(input)).toBe(output);
    },
  );

  test('an ordinary leading space is not a formula', () => {
    expect(csvSafeCell(' Ada Lovelace')).toBe(' Ada Lovelace');
    expect(csvSafeCell('   ')).toBe('   ');
  });

  test('the public report applies the same neutralization', () => {
    const csv = importIssuesToCsv([
      {
        row: 1,
        status: 'failed',
        name: '=HYPERLINK("http://evil")',
        email: ' =1',
        phone: '＝1',
        reason: '@cmd',
      },
    ]);
    // The Name cell is neutralized and CSV-quoted because it carries quotes.
    expect(csv).toContain(`"'=HYPERLINK(""http://evil"")"`);
    // Leading space, fullwidth equals and the at-sign all get the marker.
    expect(csv).toContain(`' =1`);
    expect(csv).toContain(`'＝1`);
    expect(csv).toContain(`'@cmd`);
  });
});
