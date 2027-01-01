// #211: the app-shell document-structure model. Every route inherits this;
// re-derive it per page and it will drift, which is exactly how the 17
// routes ended up with 17 different answers the first time. Do not
// re-litigate these six rules per page -- apply them.
//
// 1. Document identity. Every route sets document.title via
//    hooks/useDocumentTitle to "<page name> · Mycorrhizal CRM" (localised).
//    <html lang> always tracks the active i18next language (i18n/config.ts).
//
// 2. Landmark map -- exactly one of each per rendered page:
//      banner      the AppBar (implicit <header>, already correct)
//      navigation  the drawer's <List>, wrapped in <nav aria-label>
//      main        the content Box -- and the logged-out branch's Box too
//
// 3. Heading contract:
//      h1            the page's own title -- exactly one per route
//      h2            a section of that page
//      h3            a subsection inside a section, only where one genuinely
//                     exists
//      not a heading  titles of items in a list or timeline (use
//                     component="p"/"span" at the same variant -- do not
//                     renumber them to h3)
//    Visual size stays decoupled from level via `component`
//    (`<Typography variant="h5" component="h1">`) -- theme.ts documents h5 as
//    page-title-only, so this never collides with MuiDialogTitle (h6).
//
// 4. Location signalling. The active nav item carries aria-current="page"
//    and a visual indicator measuring >=3:1 against the adjacent unselected
//    background (a left border, not a background tint -- the old tint
//    measured 1.19:1).
//
// 5. Bypass. A skip link, first in the tab order, targeting #main-content.
//
// 6. Announcement channel. One polite live region, owned by
//    context/AnnouncerContext, reachable via useAnnouncer() by any component
//    that needs to announce a status change.

import { mdiGraphOutline, mdiNotebookOutline } from '@mdi/js';
import AccountCircleIcon from '@mui/icons-material/AccountCircle';
import CallMadeIcon from '@mui/icons-material/CallMade';
import CallReceivedIcon from '@mui/icons-material/CallReceived';
import CelebrationIcon from '@mui/icons-material/Celebration';
import ContactsIcon from '@mui/icons-material/Contacts';
import DashboardIcon from '@mui/icons-material/Dashboard';
import DeleteIcon from '@mui/icons-material/Delete';
import DomainIcon from '@mui/icons-material/Domain';
import EventNoteIcon from '@mui/icons-material/EventNote';
import ExpandLessIcon from '@mui/icons-material/ExpandLess';
import ExpandMoreIcon from '@mui/icons-material/ExpandMore';
import GroupIcon from '@mui/icons-material/Group';
import HistoryIcon from '@mui/icons-material/History';
import HomeWorkIcon from '@mui/icons-material/HomeWork';
import LogoutIcon from '@mui/icons-material/Logout';
import MapIcon from '@mui/icons-material/Map';
import MenuIcon from '@mui/icons-material/Menu';
import OpenInNewIcon from '@mui/icons-material/OpenInNew';
import SearchIcon from '@mui/icons-material/Search';
import SettingsIcon from '@mui/icons-material/Settings';
import ShareIcon from '@mui/icons-material/Share';
import StorageIcon from '@mui/icons-material/Storage';
import {
  AppBar,
  Badge,
  Box,
  Collapse,
  Divider,
  Drawer,
  IconButton,
  List,
  ListItem,
  ListItemButton,
  ListItemIcon,
  ListItemText,
  Menu,
  MenuItem,
  SvgIcon,
  Toolbar,
  Tooltip,
  Typography,
  useMediaQuery,
  useTheme,
} from '@mui/material';
import {
  Fragment,
  lazy,
  type ReactElement,
  Suspense,
  useCallback,
  useEffect,
  useId,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import {
  createBrowserRouter,
  Link,
  Navigate,
  Route,
  RouterProvider,
  Routes,
  useLocation,
  useNavigate,
} from 'react-router';
import ActivitiesPage from './ActivitiesPage';
import AuditPage from './AuditPage';
import { getShareGrantNotifications } from './api/shareGrants';
import { APP_BAR_HEIGHT } from './appBarHeight';
import {
  consumeOidcReturnPath,
  fetchAndCacheUserInfo,
  getToken,
  logoutAndRedirect,
  shouldProbeSession,
} from './auth';
import CirclesTagsPage from './CirclesTagsPage';
import CircleTagTriagePage from './CircleTagTriagePage';
import ContactDetailPage from './ContactDetailPage';
import ContactFieldsSettingsPage from './ContactFieldsSettingsPage';
import ContactSharesPage from './ContactSharesPage';
import ContactsPage from './ContactsPage';
import BrandLogo from './components/BrandLogo';
import ErrorBoundary from './components/ErrorBoundary';
import GlobalSearch from './components/GlobalSearch';
import OfflineBanner from './components/OfflineBanner';
import PasskeyEnrollmentOffer from './components/PasskeyEnrollmentOffer';
import RouteAnnouncer from './components/RouteAnnouncer';
import RouteLoadingFallback from './components/RouteLoadingFallback';
import SessionExpiredNotice from './components/SessionExpiredNotice';
import DashboardPage from './DashboardPage';
import DataSettingsPage from './DataSettingsPage';
import HouseholdsPage from './HouseholdsPage';
import { useDisabledFocusRecovery } from './hooks/useDisabledFocusRecovery';
import { useFocusClearance } from './hooks/useFocusClearance';
import { useSearchShortcut } from './hooks/useSearchShortcut';
import { useUserIsAdmin } from './hooks/useUserIsAdmin';
import { applyAccountLanguage } from './i18n/accountLanguage';
import LoginPage from './LoginPage';
import NetworkPage from './NetworkPage';
import NotesPage from './NotesPage';
import NotFoundPage from './NotFoundPage';
import OccasionsPage from './OccasionsPage';
import PrepViewPage from './PrepViewPage';
import RegisterPage from './RegisterPage';
import SettingsAboutPage from './SettingsAboutPage';
import SettingsAdministrationPage from './SettingsAdministrationPage';
import SettingsLandingPage from './SettingsLandingPage';
import SettingsPage from './SettingsPage';
// Imported statically like ContactSharesPage: lazy-loading these two reshuffled the
// shared chunk split (a 273 KiB "errorHandler" chunk tripped the new-chunk gate).
import SharedByMePage from './SharedByMePage';
import SharedWithMePage from './SharedWithMePage';
import SystemEventsPage from './SystemEventsPage';
import SystemStatusPage from './SystemStatusPage';
import { SETTINGS_AREAS } from './settingsAreas';
import UsersPage from './UsersPage';
import './App.css';
import { AuthContext, useAuth } from './context/AuthContext';
import { PendingSharesContext } from './context/PendingSharesContext';

// T98: 180 -> 256 -> 320. A top-level ListItemButton spends 48px of its width
// on padding plus a 56px icon slot, so its usable text slot is drawerWidth - 104
// (216px at 320). Settings children add `pl: 3` (8px more padding), so their
// slot is drawerWidth - 112 (208px at 320). Multi-word labels wrap at spaces,
// but a single long token cannot wrap without mid-word hyphenation. At
// 1.0625rem EB Garamond Regular, the longest unbroken nav token is now German
// "Benachrichtigungen" (a nested Settings child) at ~128.8px, which needs
// ~240.8px with the nested overhead: 256 would leave only ~15px, too close for
// platform font-rendering differences. 320 leaves ~79px headroom. The longest
// multi-word label ("Organisaties, plaatsen en huisdieren", ~229.9px) wraps
// normally at spaces. The temporary mobile drawer is capped at 100vw - 48px
// below md so a 320px phone keeps a tappable backdrop; at a 320px viewport the
// nested text slot is still 160px, enough for the 128.8px longest token.
// The first React.lazy route in the app (ADR 0031): MapLibre GL JS is heavy, so the
// map page (and the `map-vendor` chunk it pulls in) loads only when /map is opened.
const MapPage = lazy(() => import('./MapPage'));
const ShareTargetPage = lazy(() => import('./ShareTargetPage'));
const TrashPage = lazy(() => import('./TrashPage'));
const DeviceAuthPage = lazy(() => import('./DeviceAuthPage'));
const EntitiesPage = lazy(() => import('./entityPages').then((m) => ({ default: m.EntitiesPage })));
const EntityDetailPage = lazy(() =>
  import('./entityPages').then((m) => ({ default: m.EntityDetailPage })),
);
const SearchResultsPage = lazy(() => import('./SearchResultsPage'));

const drawerWidth = 320;

/** Nav label that wraps at spaces, and ellipsizes with a tooltip only if a
 * single unbroken token cannot fit the slot. The full text is always exposed
 * through the link's aria-label as well. */
function NavLabel({ text }: { text: string }) {
  const ref = useRef<HTMLSpanElement>(null);
  const [truncated, setTruncated] = useState(false);

  useLayoutEffect(() => {
    const el = ref.current;
    if (!el) return;
    const measure = () => setTruncated(el.scrollWidth > el.clientWidth + 1);
    measure();
    if (typeof ResizeObserver === 'undefined') return;
    const observer = new ResizeObserver(measure);
    observer.observe(el);
    return () => observer.disconnect();
  }, [text]);

  const label = (
    <span
      ref={ref}
      style={{
        display: 'block',
        overflow: 'hidden',
        overflowWrap: 'normal',
        hyphens: 'manual',
        textOverflow: truncated ? 'ellipsis' : undefined,
        whiteSpace: truncated ? 'nowrap' : 'normal',
      }}
    >
      {text}
    </span>
  );

  return (
    <Tooltip title={truncated ? text : ''} placement="right" disableInteractive>
      <span style={{ display: 'block', minWidth: 0 }}>{label}</span>
    </Tooltip>
  );
}

// #3355: PROVISIONAL section labels over the existing order (recorded on
// #3146; renamed or regrouped there for v2.0.0). Labels are additive and
// presentation-only: no destination moves.
type NavSectionId = 'daily' | 'explore' | 'plan' | 'manage';
const NAV_SECTION_LABEL_KEYS: Record<NavSectionId, string> = {
  daily: 'nav.sectionDaily',
  explore: 'nav.sectionExplore',
  plan: 'nav.sectionPlan',
  manage: 'nav.sectionManage',
};

interface NavItem {
  text: string;
  icon: ReactElement;
  /** Icon shown while a collapsible group is closed (carries the child's badge, #2690). */
  collapsedIcon?: ReactElement;
  path: string;
  /** Extra routes that select this item (e.g. an admin group's page routes). */
  matchPaths?: string[];
  /** Sub-items rendered under this one (a collapsible group). */
  children?: NavItem[];
  /** #3355: the section this top-level item belongs to (labelled in the drawer). */
  section?: NavSectionId;
}

// T33 nav classification: which destinations are "primary" (kept as icons in
// the phone AppBar) and which are "account-level" (collapsed into the account
// menu). Everything else is secondary and lives in the hamburger drawer.
const PRIMARY_NAV_PATHS = ['/contacts', '/notes'];
const ACCOUNT_NAV_PATHS = ['/settings', '/settings/data', '/settings/administration'];

// Scroll to top on route change
function ScrollToTop() {
  const { pathname } = useLocation();

  useEffect(() => {
    window.scrollTo(0, 0);
  }, [pathname]);

  return null;
}

// Inner component that can use useLocation (must be inside Router)
function AppContent({
  token,
  setToken,
}: {
  token: string | null;
  setToken: (token: string | null) => void;
}) {
  const { t } = useTranslation();
  const theme = useTheme();
  // Issue #3333: keep keyboard focus clear of the fixed app bar (SC 2.4.11).
  useFocusClearance();
  const location = useLocation();
  const isMobile = useMediaQuery(theme.breakpoints.down('md'));
  // Below the `sm` breakpoint the AppBar itself is the crowded surface: even
  // title + live search + account menu overflow ~360-414px. Swap to icon-only
  // primary destinations once space is tight; the account menu itself is
  // mounted at every width (#3289).
  const compactNav = useMediaQuery(theme.breakpoints.down('sm'));
  const [mobileDrawerOpen, setMobileDrawerOpen] = useState(false);
  const navigate = useNavigate();
  // #3048: Ctrl/⌘+K focuses whichever GlobalSearch is mounted -- the sidebar's
  // at >= md, the AppBar's from sm to md. Below sm no field is mounted, so the
  // shortcut opens /search like the AppBar's search button (#2692).
  const searchInputRef = useRef<HTMLInputElement>(null);
  useSearchShortcut(searchInputRef, () => void navigate('/search'), Boolean(token));
  // Standing shares (#2292): grants awaiting this user's answer, for the nav badge.
  // Re-read on navigation and whenever a page calls refreshPendingShares() (#2691:
  // answering a share on /shared-with-me does not navigate). A failed read just
  // shows no badge; a reply for an older read never overwrites a newer one.
  const [pendingShares, setPendingShares] = useState(0);
  const pendingReadSeq = useRef(0);
  const { pathname: currentPath } = location;
  const refreshPendingShares = useCallback(() => {
    const seq = ++pendingReadSeq.current;
    getShareGrantNotifications()
      .then((n) => {
        if (seq === pendingReadSeq.current) setPendingShares(n.pending_count);
      })
      .catch(() => {});
  }, []);
  const pendingSharesValue = useMemo(() => ({ refreshPendingShares }), [refreshPendingShares]);
  // currentPath re-reads the count on navigation.
  useEffect(() => {
    if (!token) return;
    refreshPendingShares();
  }, [token, currentPath, refreshPendingShares]);
  const [accountMenuAnchor, setAccountMenuAnchor] = useState<HTMLElement | null>(null);
  const accountMenuOpen = Boolean(accountMenuAnchor);

  const handleDrawerToggle = () => {
    setMobileDrawerOpen(!mobileDrawerOpen);
  };

  const handleLogout = async () => {
    await logoutAndRedirect();
  };

  // #3289: one account menu at every breakpoint. Above `sm` it replaces the
  // standalone Logout button; below `sm` it is the existing account trigger.
  const accountMenuId = useId();

  const renderAccountMenu = (): ReactElement => (
    <>
      <IconButton
        color="inherit"
        aria-label={t('app.accountMenu')}
        aria-haspopup="menu"
        aria-expanded={accountMenuOpen}
        aria-controls={accountMenuOpen ? accountMenuId : undefined}
        onClick={(e) => setAccountMenuAnchor(e.currentTarget)}
      >
        <AccountCircleIcon />
      </IconButton>
      <Menu
        anchorEl={accountMenuAnchor}
        open={accountMenuOpen}
        onClose={() => setAccountMenuAnchor(null)}
        slotProps={{ list: { id: accountMenuId } }}
      >
        {accountNavItems.map((item) => (
          <MenuItem
            key={item.path}
            component={Link}
            to={item.path}
            onClick={() => setAccountMenuAnchor(null)}
          >
            <ListItemIcon>{item.icon}</ListItemIcon>
            <ListItemText>{item.text}</ListItemText>
          </MenuItem>
        ))}
        <Divider sx={{ my: 0.5 }} />
        <MenuItem
          component="a"
          href="https://github.com/DrewBrunning/mycorrhizal-crm/issues/new"
          target="_blank"
          rel="noopener noreferrer"
          onClick={() => setAccountMenuAnchor(null)}
        >
          <ListItemIcon>
            <OpenInNewIcon />
          </ListItemIcon>
          <ListItemText>{t('app.sendFeedback')}</ListItemText>
          {/* The repo's external-link convention: the visible icon plus
              visually hidden text, so the accessible name says the link opens
              in a new tab (#3237). */}
          <Box
            component="span"
            sx={{
              position: 'absolute',
              width: 1,
              height: 1,
              overflow: 'hidden',
              clipPath: 'inset(50%)',
              whiteSpace: 'nowrap',
            }}
          >
            {` ${t('markdown.opensInNewTab')}`}
          </Box>
        </MenuItem>
        <Divider sx={{ my: 0.5 }} />
        <MenuItem
          onClick={() => {
            setAccountMenuAnchor(null);
            void handleLogout();
          }}
        >
          <ListItemIcon>
            <LogoutIcon />
          </ListItemIcon>
          <ListItemText>{t('app.logout')}</ListItemText>
        </MenuItem>
      </Menu>
    </>
  );

  // Issue #4129: keep the derived admin flag reactive to cached user_info
  // changes in this tab, storage events from other tabs, and token changes.
  const userIsAdmin = useUserIsAdmin(token);

  // ADR 0050 §6 (#3892): the drawer follows the information architecture.
  // Settings holds only the configuration groups from SETTINGS_AREAS (with
  // Administration gated behind userIsAdmin); Sharing, Audit log, Data, Trash
  // and Entities are top-level destinations. Routes live in the <Routes>
  // block; this list only places them.
  const navTree = useMemo<NavItem[]>(() => {
    // #2690: the pending-share badge sits on "Shared with me" AND on the
    // collapsed Sharing parent (renderNavItem swaps it onto the child when
    // the group opens), so it is visible from every page.
    const withPendingBadge = (icon: ReactElement): ReactElement =>
      pendingShares > 0 ? (
        <Badge
          badgeContent={pendingShares}
          color="primary"
          role="img"
          aria-label={t('nav.sharedPendingBadge', { count: pendingShares })}
        >
          {icon}
        </Badge>
      ) : (
        icon
      );
    // /shares itself is the parent item; this list holds only the two
    // standing-share pages (#2292). "Shared with me" carries the pending-share
    // badge.
    const sharingChildren: NavItem[] = [
      {
        text: t('nav.sharedWithMe'),
        icon: withPendingBadge(<CallReceivedIcon />),
        path: '/shared-with-me',
      },
      { text: t('nav.sharedByMe'), icon: <CallMadeIcon />, path: '/shared-by-me' },
    ];
    const settingsChildren: NavItem[] = SETTINGS_AREAS.filter(
      (area) => !area.adminOnly || userIsAdmin,
    ).map((area) => ({
      text: t(area.titleKey),
      icon: area.icon,
      path: area.path,
      matchPaths: area.alsoMatches,
    }));
    return [
      { text: t('nav.dashboard'), icon: <DashboardIcon />, path: '/', section: 'daily' },
      { text: t('nav.contacts'), icon: <ContactsIcon />, path: '/contacts', section: 'daily' },
      {
        text: t('nav.activities'),
        icon: <EventNoteIcon />,
        path: '/activities',
        section: 'daily',
      },
      {
        text: t('nav.notes'),
        icon: (
          <SvgIcon>
            <path d={mdiNotebookOutline} />
          </SvgIcon>
        ),
        path: '/notes',
        section: 'daily',
      },
      {
        text: t('nav.network'),
        icon: (
          <SvgIcon>
            <path d={mdiGraphOutline} />
          </SvgIcon>
        ),
        path: '/network',
        section: 'explore',
      },
      { text: t('nav.map'), icon: <MapIcon />, path: '/map', section: 'explore' },
      { text: t('nav.occasions'), icon: <CelebrationIcon />, path: '/occasions', section: 'plan' },
      {
        text: t('nav.households'),
        icon: <HomeWorkIcon />,
        path: '/households',
        section: 'plan',
      },
      { text: t('nav.circlesTags'), icon: <GroupIcon />, path: '/circles', section: 'plan' },
      { text: t('nav.entities'), icon: <DomainIcon />, path: '/entities', section: 'plan' },
      {
        text: t('nav.sharing'),
        icon: <ShareIcon />,
        collapsedIcon: withPendingBadge(<ShareIcon />),
        path: '/shares',
        section: 'manage',
        children: sharingChildren,
      },
      { text: t('nav.audit'), icon: <HistoryIcon />, path: '/audit', section: 'manage' },
      { text: t('nav.data'), icon: <StorageIcon />, path: '/settings/data', section: 'manage' },
      { text: t('nav.trash'), icon: <DeleteIcon />, path: '/trash', section: 'manage' },
      {
        text: t('nav.profile'),
        icon: <SettingsIcon />,
        path: '/settings',
        section: 'manage',
        children: settingsChildren,
      },
    ];
  }, [t, userIsAdmin, pendingShares]);

  // #3355: consecutive top-level items sharing a section render under one label.
  const navSections = useMemo(() => {
    const out: { id: NavSectionId; label: string; items: NavItem[] }[] = [];
    for (const item of navTree) {
      const id = item.section ?? 'manage';
      const last = out[out.length - 1];
      if (last && last.id === id) last.items.push(item);
      else out.push({ id, label: t(NAV_SECTION_LABEL_KEYS[id]), items: [item] });
    }
    return out;
  }, [navTree, t]);

  // Flat view of the tree (parents then their children) for path matching and
  // the phone AppBar / account menu, which do not nest.
  const mainNavItems = useMemo(
    () => navTree.flatMap((item) => [item, ...(item.children ?? [])]),
    [navTree],
  );

  // T33 information-architecture pass: the nav bar had grown to ten
  // destinations. Each is classified so the mobile AppBar knows where it
  // lives:
  //   primary — used constantly, kept as visible icons in the AppBar below sm
  //              (Contacts, Notes)
  //   account — Settings, Data settings, Administration; collapsed into the
  //              account menu instead of the main nav row
  //   everything else is secondary and lives in the hamburger drawer.
  const primaryNavItems = useMemo(
    () => mainNavItems.filter((item) => PRIMARY_NAV_PATHS.includes(item.path)),
    [mainNavItems],
  );
  const accountNavItems = useMemo(() => {
    const byPath = new Map(mainNavItems.map((item) => [item.path, item]));
    return ACCOUNT_NAV_PATHS.flatMap((path) => {
      const item = byPath.get(path);
      return item ? [item] : [];
    });
  }, [mainNavItems]);

  // #2154: select exactly one destination -- the longest nav path (including
  // any matchPaths) matching on a path-segment boundary -- and return the
  // owning item's path, so /users selects Administration and /settings/data
  // does not also light up Settings (/settings), while /contacts-archive does
  // not match /contacts.
  const currentNavPath = useMemo(() => {
    let best: string | null = null;
    let bestMatchLength = -1;
    const matchesPath = (path: string) =>
      path === '/'
        ? location.pathname === '/'
        : location.pathname === path || location.pathname.startsWith(`${path}/`);
    for (const item of mainNavItems) {
      for (const candidate of [item.path, ...(item.matchPaths ?? [])]) {
        if (!matchesPath(candidate)) continue;
        if (best === null || candidate.length > bestMatchLength) {
          best = item.path;
          bestMatchLength = candidate.length;
        }
      }
    }
    return best;
  }, [mainNavItems, location.pathname]);

  // #2175/#3892: a group is open when the current page is on it or inside it,
  // unless the user toggled that group on this very page. Overrides are keyed
  // by group path and cleared when the pathname changes so navigating
  // re-derives the default. The `at === location.pathname` check in
  // renderNavItem still matters: it avoids one render with the stale override
  // before this effect runs.
  const [groupOverrides, setGroupOverrides] = useState<
    Record<string, { at: string; open: boolean }>
  >({});
  useEffect(() => {
    setGroupOverrides((prev) => (Object.keys(prev).length === 0 ? prev : {}));
  }, [location.pathname]);

  const navLinkSx = {
    // #211: a left border, not a background tint -- the tint measured 1.19:1,
    // this measures 6.73:1 light / 6.88:1 dark (see the model comment block at
    // the top of this file).
    borderInlineStart: '3px solid transparent',
    '&.Mui-selected': {
      backgroundColor: 'selection.selected',
      borderInlineStartColor: 'primary.main',
    },
    '&.Mui-selected:hover': {
      backgroundColor: 'selection.selected',
    },
  };
  // T98: Garamond has a smaller x-height than IBM Plex Sans, so ListItemText's
  // 1rem body1 default reads shrunken here rather than merely different. T63
  // set the family and no size.
  const navLabelSlotProps = {
    primary: { sx: { fontFamily: '"EB Garamond", serif', fontSize: '1.0625rem' } },
  };

  const renderNavItem = (item: NavItem, nested = false): ReactElement => {
    const children = item.children;
    const isCurrent = item.path === currentNavPath;
    const childCurrent = !!children?.some((c) => c.path === currentNavPath);
    // The group parent stays highlighted while one of its children is the
    // current page; only the item the URL actually matches carries
    // aria-current="page" (the parent says "true": the current page is inside).
    const isSelected = isCurrent || childCurrent;
    // #3867: a group is open on its own page as well as on a child route, so
    // clicking the label lands on the group with its children expanded.
    const override = groupOverrides[item.path];
    const open =
      override?.at === location.pathname
        ? override.open
        : childCurrent || (!!children && isCurrent);
    const groupId = `nav-group-${item.path.replace(/\W+/g, '-')}`;
    return (
      <Fragment key={item.path}>
        <ListItem
          disablePadding
          secondaryAction={
            children ? (
              <IconButton
                edge="end"
                size="small"
                aria-label={t('nav.subpages', { name: item.text })}
                aria-expanded={open}
                aria-controls={groupId}
                onClick={() =>
                  setGroupOverrides((prev) => ({
                    ...prev,
                    [item.path]: { at: location.pathname, open: !open },
                  }))
                }
              >
                {open ? <ExpandLessIcon /> : <ExpandMoreIcon />}
              </IconButton>
            ) : undefined
          }
        >
          <ListItemButton
            component={Link}
            to={item.path}
            onClick={isMobile ? handleDrawerToggle : undefined}
            aria-label={item.text}
            aria-current={isCurrent ? 'page' : childCurrent ? 'true' : undefined}
            selected={isSelected}
            sx={{ ...navLinkSx, ...(nested ? { pl: 3 } : {}) }}
          >
            <ListItemIcon>
              {children && !open && item.collapsedIcon ? item.collapsedIcon : item.icon}
            </ListItemIcon>
            <ListItemText primary={<NavLabel text={item.text} />} slotProps={navLabelSlotProps} />
          </ListItemButton>
        </ListItem>
        {children ? (
          <Collapse component="li" in={open} timeout="auto" id={groupId}>
            <List disablePadding>{children.map((c) => renderNavItem(c, true))}</List>
          </Collapse>
        ) : null}
      </Fragment>
    );
  };

  // #3048: the permanent (>= md) drawer pins the global search above the nav
  // list, inside the navigation landmark; the temporary (< md) drawer is
  // unchanged because the AppBar or the /search button carries search there.
  const renderDrawerContent = (withSearch: boolean) => (
    <Box sx={{ display: 'flex', flexDirection: 'column', height: '100%' }}>
      <Toolbar />
      {/* #1792: the brand logo lives inside the navigation landmark (it used
          to sit after </nav>, so axe's `region` rule flagged it as content
          outside every landmark). The nav fills the drawer so the logo still
          pins to the bottom. */}
      <Box
        component="nav"
        aria-label={t('nav.mainLabel')}
        sx={{ display: 'flex', flexDirection: 'column', flexGrow: 1 }}
      >
        {withSearch && (
          <Box sx={{ px: 2, pt: 2, pb: 1 }}>
            <GlobalSearch variant="surface" inputRef={searchInputRef} />
          </Box>
        )}
        {navSections.map((section, index) => (
          <Fragment key={section.id}>
            {index > 0 ? <Divider aria-hidden="true" sx={{ my: 0.5 }} /> : null}
            {/* #3355: the label is plain text that names its own <ul> via
                aria-labelledby: no heading and no extra landmark. */}
            <Typography
              id={`nav-section-${section.id}`}
              data-nav-section-label=""
              component="div"
              variant="overline"
              color="text.secondary"
              sx={{ display: 'block', px: 2, pt: 1, lineHeight: 2 }}
            >
              {section.label}
            </Typography>
            <List aria-labelledby={`nav-section-${section.id}`} sx={{ py: 0 }}>
              {section.items.map((item) => renderNavItem(item))}
            </List>
          </Fragment>
        ))}
        <Box sx={{ mt: 'auto', py: 2, px: 2 }}>
          <BrandLogo height="auto" width="100%" />
        </Box>
      </Box>
    </Box>
  );

  if (!token) {
    return (
      <Box component="main" id="main-content" tabIndex={-1} sx={{ p: 2, width: '100%' }}>
        <OfflineBanner />
        <RouteAnnouncer />
        <Routes>
          <Route path="/register" element={<RegisterPage setToken={setToken} />} />
          <Route path="*" element={<LoginPage setToken={setToken} />} />
        </Routes>
      </Box>
    );
  }

  return (
    <>
      <Box
        component="a"
        href="#main-content"
        sx={{
          position: 'absolute',
          left: -9999,
          top: 0,
          zIndex: (theme) => theme.zIndex.drawer + 2,
          p: 2,
          bgcolor: 'background.paper',
          color: 'text.primary',
          '&:focus': { left: 0 },
        }}
      >
        {t('nav.skipToContent')}
      </Box>
      <AppBar
        position="fixed"
        sx={{
          zIndex: (theme) => theme.zIndex.drawer + 1,
        }}
      >
        {/* #3356: every bar control is a 44px touch target (the MUI default
            icon button is 40px). */}
        <Toolbar sx={{ '& .MuiIconButton-root': { minWidth: 44, minHeight: 44 } }}>
          {isMobile && (
            <IconButton
              edge="start"
              color="inherit"
              aria-label={
                pendingShares > 0
                  ? t('app.openNavigationWithPending', { count: pendingShares })
                  : t('app.openNavigation')
              }
              aria-expanded={mobileDrawerOpen}
              aria-controls={mobileDrawerOpen ? 'mobile-nav-drawer' : undefined}
              onClick={handleDrawerToggle}
              sx={{ mr: 0.5 }}
            >
              {pendingShares > 0 ? (
                <Badge
                  badgeContent={pendingShares}
                  // Cream chip with dark text: the theme's secondary colour is
                  // low-contrast against the dark AppBar.
                  sx={{
                    '& .MuiBadge-badge': { bgcolor: 'background.paper', color: 'text.primary' },
                  }}
                  // The button name carries the count (#2906); the visible badge
                  // is decoration and must not shadow it.
                  aria-hidden
                >
                  <MenuIcon />
                </Badge>
              ) : (
                <MenuIcon />
              )}
            </IconButton>
          )}
          {/* #3048: at >= md the brand mark lives in the sidebar, so the slim
              top bar drops the duplicate title and keeps the account menu. */}
          {isMobile ? (
            <Typography
              variant="h6"
              component={Link}
              to="/"
              onClick={() => {}}
              noWrap
              sx={{
                flexGrow: 1,
                // #2874: the title is branding, not an action. Below `md` the
                // AppBar also holds the search box and the account
                // menu button; under a 40%-expanded locale (~German/French) the row
                // is a couple of pixels too tight at the `sm` edge, and without
                // `minWidth: 0` the flex row squeezes the controls below their content
                // width instead of ellipsizing the brand.
                minWidth: 0,
                display: { xs: 'none', sm: 'flex' },
                alignItems: 'center',
                minHeight: 44,
                textDecoration: 'none',
                color: 'inherit',
                fontFamily: '"EB Garamond", serif',
                fontWeight: 600,
                '&:hover': { opacity: 0.8 },
              }}
            >
              {t('app.title')}
            </Typography>
          ) : (
            <Box sx={{ flexGrow: 1 }} />
          )}

          {compactNav ? (
            // Phone-width AppBar (T33): primary destinations stay directly
            // visible as icon-only buttons (each carries an aria-label — no
            // accessible name is dropped when the label is), secondary items
            // live in the hamburger drawer, and account-level items collapse
            // into the account menu.
            <>
              {primaryNavItems.map((item) => (
                <IconButton
                  key={item.path}
                  component={Link}
                  to={item.path}
                  color="inherit"
                  aria-label={item.text}
                  sx={{ mr: 0.5 }}
                >
                  {item.icon}
                </IconButton>
              ))}
              <Box sx={{ flexGrow: 1 }} />
              {/* #2692: the AppBar has no room for the search box here, so this
                  opens the results page, which carries its own search field. */}
              <IconButton
                color="inherit"
                aria-label={t('globalSearch.open')}
                component={Link}
                to="/search"
                sx={{ mr: 0.5 }}
              >
                <SearchIcon />
              </IconButton>
              {renderAccountMenu()}
            </>
          ) : (
            <>
              {isMobile && <GlobalSearch inputRef={searchInputRef} />}
              {renderAccountMenu()}
            </>
          )}
        </Toolbar>
      </AppBar>

      {/* Mobile drawer */}
      <Drawer
        variant="temporary"
        open={mobileDrawerOpen}
        onClose={handleDrawerToggle}
        slotProps={{ paper: { id: 'mobile-nav-drawer' } }}
        sx={{
          display: { xs: 'block', md: 'none' },
          // The paper scrolls inside the viewport; without scroll padding a
          // nav link focused from below comes to rest under the fixed app bar.
          '& .MuiDrawer-paper': {
            boxSizing: 'border-box',
            width: `min(${drawerWidth}px, calc(100vw - 48px))`,
            scrollPaddingTop: APP_BAR_HEIGHT,
          },
        }}
      >
        {renderDrawerContent(false)}
      </Drawer>

      {/* Desktop drawer. #3048: mounted only at >= md (not just hidden), so
          below md the shell exposes no navigation landmark until the
          hamburger opens the temporary drawer, and only one GlobalSearch is
          ever mounted for Ctrl/⌘+K to target. */}
      {!isMobile && (
        <Drawer
          variant="permanent"
          sx={{
            display: { xs: 'none', md: 'block' },
            width: drawerWidth,
            flexShrink: 0,
            // #1788: the paper below is `position: fixed` (viewport tall), so on a
            // page taller than the viewport -- or in a full-page capture -- the
            // sidebar surface used to stop after one screen and leave a visible
            // background step. This in-flow column stretches the full height of
            // the app, so paint the same surface (and the divider edge) on it too.
            backgroundColor: 'background.paper',
            boxShadow: (theme) => `inset -1px 0 0 ${theme.palette.divider}`,
            '& .MuiDrawer-paper': {
              width: drawerWidth,
              boxSizing: 'border-box',
              scrollPaddingTop: APP_BAR_HEIGHT,
            },
          }}
        >
          {renderDrawerContent(true)}
        </Drawer>
      )}

      <Box
        component="main"
        id="main-content"
        tabIndex={-1}
        sx={{
          flexGrow: 1,
          p: 2,
          // `min-width: auto` (the flex default) stops this item shrinking below
          // its content's intrinsic width, so a wide child (the contact
          // timeline, the network controls, the settings tables) would force
          // the page to scroll horizontally at phone widths instead of the
          // child scrolling/containing itself. minWidth: 0 lets the page
          // column take the viewport and the children handle their own
          // overflow (T32/T33).
          minWidth: 0,
          width: { md: `calc(100% - ${drawerWidth}px)` },
          mt: 7,
        }}
      >
        {/* Issue #557: scoped to the routed page, not the whole app shell,
            so a crash here leaves the AppBar/drawer/search (and anything
            <SessionExpiredGate> is showing) intact -- "Try Again" retries
            just this subtree instead of forcing a full reload. Keyed by
            pathname so navigating to a different route recovers on its own;
            an ErrorBoundary's caught-error state does not otherwise clear
            just because its children changed. */}
        <SessionExpiredNotice />
        {/* One-time post-sign-in offer to add a passkey (LoginPage queues it). */}
        <PasskeyEnrollmentOffer />
        <OfflineBanner />
        <RouteAnnouncer />
        <ErrorBoundary key={location.pathname} name="Page">
          <PendingSharesContext.Provider value={pendingSharesValue}>
            <Routes>
              <Route
                path="/contacts"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <ContactsPage />
                  </Suspense>
                }
              />
              <Route
                path="/contacts/:id"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <ContactDetailPage />
                  </Suspense>
                }
              />
              <Route
                path="/contacts/:id/prep"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <PrepViewPage />
                  </Suspense>
                }
              />
              <Route
                path="/notes"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <NotesPage />
                  </Suspense>
                }
              />
              <Route
                path="/activities"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <ActivitiesPage />
                  </Suspense>
                }
              />
              <Route
                path="/occasions"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <OccasionsPage />
                  </Suspense>
                }
              />
              <Route
                path="/settings"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <SettingsLandingPage />
                  </Suspense>
                }
              />
              <Route
                path="/settings/account"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <SettingsPage section="account" />
                  </Suspense>
                }
              />
              <Route
                path="/settings/appearance"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <SettingsPage section="appearance" />
                  </Suspense>
                }
              />
              <Route
                path="/settings/privacy"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <SettingsPage section="privacy" />
                  </Suspense>
                }
              />
              <Route
                path="/settings/contacts-fields"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <ContactFieldsSettingsPage />
                  </Suspense>
                }
              />
              <Route
                path="/settings/tracking"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <SettingsPage section="tracking" />
                  </Suspense>
                }
              />
              <Route
                path="/settings/integrations"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <SettingsPage section="integrations" />
                  </Suspense>
                }
              />
              <Route
                path="/settings/administration"
                element={
                  userIsAdmin ? (
                    <Suspense fallback={<RouteLoadingFallback />}>
                      <SettingsAdministrationPage />
                    </Suspense>
                  ) : (
                    <Navigate to="/" replace />
                  )
                }
              />
              <Route
                path="/settings/about"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <SettingsAboutPage />
                  </Suspense>
                }
              />
              <Route
                path="/settings/data"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <DataSettingsPage />
                  </Suspense>
                }
              />
              <Route
                path="/network"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <NetworkPage />
                  </Suspense>
                }
              />
              <Route
                path="/map"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <MapPage />
                  </Suspense>
                }
              />
              <Route
                path="/households"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <HouseholdsPage />
                  </Suspense>
                }
              />
              <Route
                path="/circles"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <CirclesTagsPage />
                  </Suspense>
                }
              />
              <Route path="/tags" element={<Navigate to="/circles?tab=tags" replace />} />
              <Route
                path="/shares"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <ContactSharesPage />
                  </Suspense>
                }
              />
              <Route
                path="/shared-with-me"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <SharedWithMePage />
                  </Suspense>
                }
              />
              <Route
                path="/shared-by-me"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <SharedByMePage />
                  </Suspense>
                }
              />
              <Route
                path="/device"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <DeviceAuthPage />
                  </Suspense>
                }
              />
              <Route
                path="/trash"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <TrashPage />
                  </Suspense>
                }
              />
              <Route
                path="/search"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <SearchResultsPage />
                  </Suspense>
                }
              />
              <Route
                path="/share"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <ShareTargetPage />
                  </Suspense>
                }
              />
              <Route
                path="/entities"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <EntitiesPage />
                  </Suspense>
                }
              />
              <Route
                path="/entities/:id"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <EntityDetailPage />
                  </Suspense>
                }
              />
              <Route
                path="/audit"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <AuditPage />
                  </Suspense>
                }
              />
              <Route
                path="/users"
                element={
                  userIsAdmin ? (
                    <Suspense fallback={<RouteLoadingFallback />}>
                      <UsersPage />
                    </Suspense>
                  ) : (
                    <Navigate to="/" replace />
                  )
                }
              />
              <Route
                path="/system-events"
                element={
                  userIsAdmin ? (
                    <Suspense fallback={<RouteLoadingFallback />}>
                      <SystemEventsPage />
                    </Suspense>
                  ) : (
                    <Navigate to="/" replace />
                  )
                }
              />
              <Route
                path="/system-status"
                element={
                  userIsAdmin ? (
                    <Suspense fallback={<RouteLoadingFallback />}>
                      <SystemStatusPage />
                    </Suspense>
                  ) : (
                    <Navigate to="/" replace />
                  )
                }
              />
              <Route path="/api-tokens" element={<Navigate to="/settings/account" replace />} />
              <Route
                path="/circle-tag-triage"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <CircleTagTriagePage />
                  </Suspense>
                }
              />
              <Route
                path="/"
                element={
                  <Suspense fallback={<RouteLoadingFallback />}>
                    <DashboardPage />
                  </Suspense>
                }
              />
              {/* Issue #1793: the logged-in shell used to redirect /login away
                even when the cached user_info outlived the session cookie,
                making an explicit visit a dead end. Let the form render so a
                stale-cache visitor can sign in again. */}
              <Route path="/login" element={<LoginPage setToken={setToken} />} />
              <Route path="/register" element={<Navigate to="/" replace />} />
              <Route path="*" element={<NotFoundPage />} />
            </Routes>
          </PendingSharesContext.Provider>
        </ErrorBoundary>
      </Box>
    </>
  );
}

// Issue #805: react-router's useBlocker (the discard guards' in-app route
// navigation protection) only works under a *data* router -- the plain
// <BrowserRouter>+<Routes> this file used never installed the DataRouterContext
// useBlocker reads. The route tree is therefore moved onto a data router,
// created once at module scope (RouterProvider refuses to own a router that is
// recreated on render). AppContent still renders the declarative <Routes>
// tree inside it, so the ~800-line logged-in/logged-out shell and its two
// per-auth route branches move over without a behavioural rewrite -- the
// top-level match is deliberately a single catch-all. What changes is the
// context RouterProvider now installs: useDiscardGuard's navigation blocker
// is live, so a dirty dialog intercepts a drawer link, a programmatic
// navigate, or a browser Back/Forward instead of silently unmounting.
function AppRoot() {
  const { token, setToken } = useAuth();
  return (
    <>
      <ScrollToTop />
      <Box sx={{ display: 'flex' }}>
        <AppContent token={token} setToken={setToken} />
      </Box>
    </>
  );
}

const router = createBrowserRouter([{ path: '*', element: <AppRoot /> }]);

function App() {
  const [token, setToken] = useState(getToken());

  // Here rather than in the shell so signed-out pages and the session-expired
  // prompt (rendered outside App, same document) are covered too.
  useDisabledFocusRecovery();

  useEffect(() => {
    // Refresh the account from the server at start (#2685, #2718): restores the
    // session after an SSO redirect (the server set the auth cookie but
    // localStorage is empty) and applies preferences changed on another device,
    // such as the UI language. A plain signed-out visit skips the probe.
    if (!shouldProbeSession()) return;
    const hadSession = getToken() !== null;
    // fetchAndCacheUserInfo catches its own errors and resolves to null.
    void fetchAndCacheUserInfo().then((info) => {
      if (!info) return;
      if (!hadSession) setToken(getToken());
      applyAccountLanguage(info.language);
      // Issue #3748: an SSO callback always lands on "/", so restore the
      // validated relative page the user started from (e.g. /device?user_code=).
      const returnPath = consumeOidcReturnPath();
      if (returnPath !== null) void router.navigate(returnPath, { replace: true });
    });
  }, []);

  useEffect(() => {
    // Listen for storage changes (e.g., logout in another tab)
    const onStorage = (e: StorageEvent) => {
      if (e.key === 'user_info') {
        setToken(getToken());
      }
    };
    window.addEventListener('storage', onStorage);
    return () => window.removeEventListener('storage', onStorage);
  }, []);

  return (
    <AuthContext.Provider value={{ token, setToken }}>
      <RouterProvider router={router} />
    </AuthContext.Provider>
  );
}

export default App;
