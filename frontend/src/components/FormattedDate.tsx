import type { CSSProperties, ReactNode } from 'react';
import { formatDateWithFormat, getDateFormat, useOptionalDateFormat } from '../DateFormatProvider';

interface FormattedDateProps {
  /**
   * A timestamp (RFC 3339) or a calendar date (`YYYY-MM-DD` / `--MM-DD`).
   * Calendar-only values keep their calendar digits in `dateTime`; timestamps
   * are normalised to ISO 8601.
   */
  value: string;
  /** Inclusive end of a date range. The machine value becomes an ISO interval. */
  endValue?: string | null;
  /**
   * Visible text. Defaults to the user's saved date format. Pass this where a
   * caller already renders a custom label (a relative date, a range, a
   * year-less birthday) so the visible text does not change.
   */
  children?: ReactNode;
  className?: string;
  style?: CSSProperties;
}

const DATE_ONLY = /^\d{4}-\d{2}-\d{2}$/;
const YEARLESS_DATE = /^--\d{2}-\d{2}$/;

/**
 * The ISO 8601 value for `<time dateTime>`: a calendar day stays date-only
 * (with its year-less `--MM-DD` form intact), a real instant is normalised to
 * UTC. An unparseable string is passed through rather than throwing.
 */
function toDateTime(value: string): string {
  if (DATE_ONLY.test(value) || YEARLESS_DATE.test(value)) return value;
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? value : date.toISOString();
}

/**
 * A date or time with a machine-readable equivalent (WCAG 3.0 draft 2.2.2
 * Numerical metadata available, issue #3235).
 *
 * Renders `<time dateTime="…">` around exactly the text the user sees, so
 * assistive technology and user agents get an ISO 8601 value independent of
 * the user's Date format preference. There is no visual change.
 */
export default function FormattedDate({
  value,
  endValue,
  children,
  className,
  style,
}: FormattedDateProps) {
  const dateFormat = useOptionalDateFormat();
  const start = toDateTime(value);
  const end = endValue ? toDateTime(endValue) : null;
  const dateTime = end ? `${start}/${end}` : start;
  // Presentational callers (feed rows, previews) may render outside the
  // provider; fall back to the stored preference rather than throwing.
  const formatDate =
    dateFormat?.formatDate ?? ((date: string) => formatDateWithFormat(date, getDateFormat()));

  return (
    <time dateTime={dateTime} className={className} style={style}>
      {children ?? formatDate(value)}
    </time>
  );
}
