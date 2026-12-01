import Avatar, { type AvatarProps } from '@mui/material/Avatar';
import { useTheme } from '@mui/material/styles';
import { avatarPaletteIndex, contactInitials } from '../utils/avatarPalette';

export interface ContactAvatarProps extends Omit<AvatarProps, 'src' | 'children'> {
  firstname?: string;
  lastname?: string;
  /** For single-name records (dashboard birthday/occasion rows). */
  name?: string;
  photo?: string | null;
  /** Stable identity, normally the numeric contact id. */
  seed?: string;
}

/**
 * A photo-less contact avatar that still looks like a person. The fill comes
 * from the active theme's eight-colour palette, keyed by a stable seed so it
 * does not flicker between renders or change when a contact is renamed.
 */
export default function ContactAvatar({
  firstname = '',
  lastname = '',
  name = '',
  photo,
  seed,
  sx,
  ...rest
}: ContactAvatarProps) {
  const theme = useTheme();
  const displayName = [firstname, lastname].filter(Boolean).join(' ').trim() || name.trim();
  const words = displayName.split(/\s+/).filter(Boolean);
  const initials = contactInitials(
    firstname || (words.length > 1 ? words[0] : displayName),
    lastname || (words.length > 1 ? (words.at(-1) ?? '') : ''),
  );
  const fills = theme.palette.avatar ?? [];
  const fill =
    fills.length > 0 ? fills[avatarPaletteIndex(seed || displayName) % fills.length] : null;
  const sxList = Array.isArray(sx) ? sx : [sx];

  return (
    <Avatar
      {...rest}
      src={photo || undefined}
      sx={[
        {
          bgcolor: fill?.main ?? 'primary.main',
          color: fill?.contrastText ?? 'primary.contrastText',
        },
        ...sxList,
      ]}
    >
      {initials}
    </Avatar>
  );
}
