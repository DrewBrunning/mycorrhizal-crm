import { Box, Card, CardContent, Divider, Link, Typography } from '@mui/material';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link as RouterLink } from 'react-router';
import { type Contact, getContactsByUid } from '../api/contacts';
import {
  formatHouseholdAddress,
  type Household,
  type HouseholdMember,
  listHouseholds,
} from '../api/households';

interface ContactHouseholdsProps {
  contactUid: string;
}

// ContactHouseholds is the contact page's "Lives at" block (#3163): every
// household the contact belongs to, with its shared address, the contact's own
// role, and the co-members as links. Renders nothing when the contact is in no
// household (or the lookup fails — it is supplementary, never an error banner).
export default function ContactHouseholds({ contactUid }: ContactHouseholdsProps) {
  const { t } = useTranslation();
  const [households, setHouseholds] = useState<Household[]>([]);
  const [members, setMembers] = useState<HouseholdMember[]>([]);
  const [contactsByUid, setContactsByUid] = useState<Map<string, Contact>>(new Map());

  useEffect(() => {
    let cancelled = false;
    setHouseholds([]);
    setMembers([]);
    listHouseholds({ member_vcard_uid: contactUid, include_members: true })
      .then(async (res) => {
        if (cancelled) return;
        const found = res.households ?? [];
        const rows = res.members ?? [];
        setHouseholds(found);
        setMembers(rows);
        const others = rows.map((m) => m.member_vcard_uid).filter((uid) => uid !== contactUid);
        if (others.length > 0) {
          const resolved = await getContactsByUid(others);
          if (!cancelled) setContactsByUid(resolved);
        }
      })
      .catch(() => {
        // Supplementary block: show nothing rather than an error.
      });
    return () => {
      cancelled = true;
    };
  }, [contactUid]);

  if (households.length === 0) return null;

  return (
    <Card sx={{ mb: 2 }}>
      <CardContent sx={{ py: 2 }}>
        <Typography variant="subtitle1" component="h2" sx={{ fontWeight: 600, mb: 1 }}>
          {t('household.livesAt')}
        </Typography>
        <Divider sx={{ mb: 1.5 }} />
        {households.map((household) => {
          const own = members.find(
            (m) => m.household_id === household.id && m.member_vcard_uid === contactUid,
          );
          const coMembers = members.filter(
            (m) => m.household_id === household.id && m.member_vcard_uid !== contactUid,
          );
          const address = formatHouseholdAddress(household.address);
          return (
            <Box key={household.id} sx={{ mb: 1.5, minWidth: 0 }}>
              <Link component={RouterLink} to="/households" sx={{ fontWeight: 600 }}>
                {household.name}
              </Link>
              {address && (
                <Typography
                  variant="body2"
                  sx={{ color: 'text.secondary', overflowWrap: 'anywhere' }}
                >
                  {address}
                </Typography>
              )}
              {own?.role && (
                <Typography variant="body2" sx={{ color: 'text.secondary' }}>
                  {t('household.yourRole', {
                    role: t(`household.roles.${own.role}`, own.role),
                  })}
                </Typography>
              )}
              {coMembers.length > 0 && (
                <Typography variant="body2" component="div" sx={{ overflowWrap: 'anywhere' }}>
                  {t('household.alsoHere')}{' '}
                  {coMembers.map((m, i) => {
                    const contact = contactsByUid.get(m.member_vcard_uid);
                    const label = contact
                      ? `${contact.firstname} ${contact.lastname}`.trim()
                      : m.member_vcard_uid;
                    return (
                      <span key={m.id}>
                        {i > 0 && ', '}
                        {contact ? (
                          <Link component={RouterLink} to={`/contacts/${contact.ID}`}>
                            {label}
                          </Link>
                        ) : (
                          label
                        )}
                      </span>
                    );
                  })}
                </Typography>
              )}
            </Box>
          );
        })}
      </CardContent>
    </Card>
  );
}
