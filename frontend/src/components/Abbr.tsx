import { useTranslation } from 'react-i18next';

/** The abbreviations the UI explains, keyed by their `glossary.<key>` translation. */
export type GlossaryTerm = 'carddav' | 'caldav' | 'api' | 'csv' | 'vcf' | 'vcard' | 'json' | 'oidc';

/** The canonical visible spelling of each term. */
export const GLOSSARY_LABELS: Record<GlossaryTerm, string> = {
  carddav: 'CardDAV',
  caldav: 'CalDAV',
  api: 'API',
  csv: 'CSV',
  vcf: 'VCF',
  vcard: 'vCard',
  json: 'JSON',
  oidc: 'OIDC',
};

interface AbbrProps {
  term: GlossaryTerm;
}

/**
 * The first use of a technical abbreviation, with its expansion as the
 * `<abbr title>` tooltip (WCAG 3.0 draft 2.2.3 Abbreviations explained, issue
 * #3236). Repeat uses stay plain text.
 *
 * The visible spelling is an acronym, identical in every locale, so it carries
 * `translate="no"`: translation tooling must not localize "CSV", and the qps
 * pseudo-locale pass must not report it as untranslated copy. The expansion in
 * `title` *is* translated.
 */
export default function Abbr({ term }: AbbrProps) {
  const { t } = useTranslation();
  return (
    // The acronym is canonical in every locale and must stay literal; only the
    // `title` expansion is translated (#3295).
    <abbr title={t(`glossary.${term}`)} translate="no">
      {GLOSSARY_LABELS[term]}
    </abbr>
  );
}
