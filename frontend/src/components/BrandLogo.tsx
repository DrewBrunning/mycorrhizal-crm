import { Box } from '@mui/material';
import { useTranslation } from 'react-i18next';

interface BrandLogoProps {
  height?: number | string;
  width?: number | string;
}

// The mark is a flat, transparent PNG; using it as an alpha mask lets the
// fill come from the active theme's primary without shipping one asset per
// theme. The light and dark PNGs have the same alpha channel, so either works
// as the mask.
const MASK_URL = 'url(/mycorrhizal-logo-light_512.png)';

/**
 * The Mycorrhizal mark, painted with `primary.main`.
 *
 * A CSS mask is used rather than an `<img>` or a hue-rotate filter: the fill
 * is exactly the theme role (including Graphite's near-black and Professional's
 * blue), and the anti-aliased edges stay crisp. `role="img"` plus `aria-label`
 * replaces the image's native alt text.
 */
export default function BrandLogo({ height = 'auto', width = 'auto' }: BrandLogoProps) {
  const { t } = useTranslation();
  // The mark is square. When only a height is given the mask would otherwise
  // fill the parent's width (an auto-width block), so derive a matching width.
  const resolvedWidth = width === 'auto' && height !== 'auto' ? height : width;

  return (
    <Box
      role="img"
      aria-label={t('app.title')}
      sx={{
        width: resolvedWidth,
        height,
        aspectRatio: '1 / 1',
        flexShrink: 0,
        backgroundColor: 'primary.main',
        maskImage: MASK_URL,
        maskSize: 'contain',
        maskRepeat: 'no-repeat',
        maskPosition: 'center',
        WebkitMaskImage: MASK_URL,
        WebkitMaskSize: 'contain',
        WebkitMaskRepeat: 'no-repeat',
        WebkitMaskPosition: 'center',
        // #3098: forced colours override background-color with Canvas, which
        // would paint the mask in the page colour. Fill with CanvasText.
        '@media (forced-colors: active)': {
          forcedColorAdjust: 'none',
          backgroundColor: 'CanvasText',
        },
      }}
    />
  );
}
