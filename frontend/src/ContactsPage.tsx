import BookmarkAddIcon from '@mui/icons-material/BookmarkAdd';
import ClearIcon from '@mui/icons-material/Clear';
import DifferenceIcon from '@mui/icons-material/Difference';
import FileUploadIcon from '@mui/icons-material/FileUpload';
import FilterListIcon from '@mui/icons-material/FilterList';
import MoreVertIcon from '@mui/icons-material/MoreVert';
import PersonAddIcon from '@mui/icons-material/PersonAdd';
import SearchIcon from '@mui/icons-material/Search';
import StarIcon from '@mui/icons-material/Star';
import StarBorderIcon from '@mui/icons-material/StarBorder';
import {
  Alert,
  Box,
  Button,
  Card,
  Checkbox,
  Chip,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  Fab,
  FormControl,
  FormControlLabel,
  IconButton,
  InputAdornment,
  InputLabel,
  ListItemIcon,
  ListItemText,
  Menu,
  MenuItem,
  Select,
  Stack,
  Switch,
  TablePagination,
  TextField,
  Typography,
  useMediaQuery,
  useTheme,
} from '@mui/material';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate, useSearchParams } from 'react-router';
import { getCurrentUser } from './api/admin';
import { type BulkAction, runBulkOperation } from './api/bulkOperations';
import { type Contact, favoriteContact, unfavoriteContact } from './api/contacts';
import { type FieldDefinition, getFieldDefinitions } from './api/fieldDefinitions';
import {
  createSavedContactView,
  deleteSavedContactView,
  listSavedContactViews,
  type SavedContactView,
  type SavedContactViewInput,
  updateSavedContactView,
} from './api/savedViews';
import { APP_BAR_HEIGHT, APP_BAR_HEIGHT_VAR } from './appBarHeight';
import { getCachedSelfContactVCardUID } from './auth';
import AddContactDialog from './components/AddContactDialog';
import BulkActionsBar from './components/BulkActionsBar';
import BulkEditFieldsDialog, { type BulkFieldsPayload } from './components/BulkEditFieldsDialog';
import BulkMergeDialog from './components/BulkMergeDialog';
import ContactAvatar from './components/ContactAvatar';
import ImportContactsDialog from './components/ImportContactsDialog';
import { ContactListSkeleton } from './components/LoadingSkeletons';
import MergeContactsDialog from './components/MergeContactsDialog';
import PageHeader from './components/PageHeader';
import PeopleViewSwitcher from './components/PeopleViewSwitcher';
import ReviewDuplicatesDialog from './components/ReviewDuplicatesDialog';
import SearchNotesActivities from './components/SearchNotesActivities';
import Surface from './components/Surface';
import { type ContactFieldKey, resolveEnabledFields } from './contactFields';
import { useAnnouncer } from './context/AnnouncerContext';
import { useSnackbar } from './context/SnackbarContext';
import { useCircles } from './hooks/useCircles';
import { useContactCounts } from './hooks/useContactCounts';
import { useContacts } from './hooks/useContacts';
import { useDocumentTitle } from './hooks/useDocumentTitle';
import { useSearch } from './hooks/useSearch';
import { useTags } from './hooks/useTags';
import { getErrorMessageOr } from './utils/errorHandler';

// #2188: supported ?size= values; 50 is the default (was 10 with Load more).
const PAGE_SIZE_OPTIONS = [25, 50, 100];
const DEFAULT_PAGE_SIZE = 50;

/** Viewports at most this tall (>= a 400% zoom of a 1280x1024 window) do not pin the filter block. */
const SHORT_VIEWPORT_MAX_HEIGHT_PX = 480;

export default function ContactsPage() {
  const { t } = useTranslation();
  useDocumentTitle(t('nav.contacts'));
  const { announce } = useAnnouncer();
  const { showError, showSuccess } = useSnackbar();
  const navigate = useNavigate();
  const [searchParams, setSearchParams] = useSearchParams();
  // The committed (debounced) search term — the URL's `?search=` param is the
  // source of truth and drives the list query; the text field below owns it.
  const searchQuery = searchParams.get('search') || '';
  const [selectedCircle, setSelectedCircle] = useState('');
  const {
    circles,
    circleNamesByUid,
    loading: circlesLoading,
    refresh: refreshCircles,
  } = useCircles();
  const { tags, tagNamesByUid, refresh: refreshTags } = useTags();
  const { result: searchResult, runSearch } = useSearch();

  // The search field is a draft: as-you-type input, debounced into the URL
  // (300ms, two-character minimum — matching the backend's own two-rune gate).
  // `searchInput` mirrors the field; `searchQuery` (above) is the committed
  // value the list actually queries. `ownWriteRef` tracks the value this
  // component itself last wrote, so the resync effect can tell "the URL
  // changed because we wrote it" (ignore) apart from "something else
  // navigated here" (seed the field) — the exact bug SearchPage's comment
  // documented; ported rather than rediscovered.
  const [searchInput, setSearchInput] = useState(searchQuery);
  // #1788: below `sm` the toolbar's nine controls pushed the first contact
  // ~500px down the screen. Phones get a compact layout instead: filters in a
  // dialog behind one button, Import/Review duplicates in an overflow menu, and
  // Add Contact as a FAB.
  const theme = useTheme();
  const phone = useMediaQuery(theme.breakpoints.down('sm'));
  const [filtersOpen, setFiltersOpen] = useState(false);
  const [moreAnchor, setMoreAnchor] = useState<HTMLElement | null>(null);
  const ownWriteRef = useRef(searchQuery);
  const [filterBlock, setFilterBlock] = useState<HTMLElement | null>(null);

  // WCAG 2.4.11 (#3210 follow-up): while the filter block is pinned under the
  // app bar, a row control focused from below (Shift+Tab) would rest under it,
  // because the global scroll-padding-top only clears the app bar. Add the
  // block's live height (it grows with the filter panel and the bulk-action
  // bar) to the scroll padding; a static block (short viewports) adds nothing.
  useEffect(() => {
    if (!filterBlock) return;
    const root = document.documentElement;
    const previous = root.style.scrollPaddingTop;
    const apply = () => {
      const pinned = getComputedStyle(filterBlock).position === 'sticky';
      root.style.scrollPaddingTop = pinned
        ? `calc(var(${APP_BAR_HEIGHT_VAR}) + ${Math.ceil(filterBlock.getBoundingClientRect().height)}px)`
        : previous;
    };
    apply();
    const observer = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(apply);
    observer?.observe(filterBlock);
    window.addEventListener('resize', apply);
    return () => {
      observer?.disconnect();
      window.removeEventListener('resize', apply);
      root.style.scrollPaddingTop = previous;
    };
  }, [filterBlock]);

  useEffect(() => {
    if (searchQuery !== ownWriteRef.current) {
      setSearchInput(searchQuery);
    }
  }, [searchQuery]);

  useEffect(() => {
    const timer = setTimeout(() => {
      const next = searchInput.trim().length >= 2 ? searchInput.trim() : '';
      ownWriteRef.current = next;
      if (next === searchQuery) return;
      setSearchParams(
        (prev) => {
          const nextParams = new URLSearchParams(prev);
          if (next) nextParams.set('search', next);
          else nextParams.delete('search');
          nextParams.delete('page');
          return nextParams;
        },
        { replace: true },
      );
    }, 300);
    return () => clearTimeout(timer);
  }, [searchInput, searchQuery, setSearchParams]);

  // Cross-entity search (notes/activities) fires in parallel with the list and
  // is only ever additive — the contact cards never wait on it (trap #3).
  useEffect(() => {
    void runSearch(searchQuery);
  }, [searchQuery, runSearch]);

  // Saved views are a best-effort per-user preference list: a fetch failure
  // hides the bar rather than blocking the contacts list.
  useEffect(() => {
    let cancelled = false;
    listSavedContactViews()
      .then((views) => {
        if (!cancelled) setSavedViews(views);
      })
      .catch(() => {
        if (!cancelled) setSavedViews([]);
      });
    return () => {
      cancelled = true;
    };
  }, []);

  const [addDialogOpen, setAddDialogOpen] = useState(false);
  const [importDialogOpen, setImportDialogOpen] = useState(false);
  const [reviewDuplicatesOpen, setReviewDuplicatesOpen] = useState(false);
  // T92: the two contacts selected for a bulk merge, in pair mode (neither is
  // privileged — the user picks the keeper inside the dialog). Resolved from
  // the loaded page rather than a fresh lookup, since selection is keyed by
  // VCardUID but the merge endpoint takes numeric IDs (Contact.ID).
  const [mergePair, setMergePair] = useState<{ a: Contact; b: Contact } | null>(null);
  // #2197: three or more selected contacts go through the primary-picker flow.
  const [mergeGroup, setMergeGroup] = useState<Contact[] | null>(null);
  const [enabledFields, setEnabledFields] = useState<Set<ContactFieldKey>>(() =>
    resolveEnabledFields(null),
  );
  const [showArchived, setShowArchived] = useState(false);
  // Issue #3835: saved contact-list views — named per-user filter+sort lenses
  // loaded from the server and shown above the filter block.
  const [savedViews, setSavedViews] = useState<SavedContactView[]>([]);
  const [savedViewDialog, setSavedViewDialog] = useState<
    { mode: 'create' } | { mode: 'rename'; view: SavedContactView } | null
  >(null);
  const [savedViewName, setSavedViewName] = useState('');
  const [savedViewError, setSavedViewError] = useState<string | null>(null);
  const [savedViewSaving, setSavedViewSaving] = useState(false);
  const [savedViewMenu, setSavedViewMenu] = useState<{
    anchor: HTMLElement;
    view: SavedContactView;
  } | null>(null);
  const [savedViewNotice, setSavedViewNotice] = useState<string | null>(null);
  const [pendingSavedCircle, setPendingSavedCircle] = useState<string | null>(null);
  // #2188: classic pagination. The URL's ?page= (1-based) and ?size= own the
  // position, so reload/back/shared links keep it. Unsupported values fall
  // back to page 1 / the default size rather than erroring. Page one and the
  // default size are the absent-param state, keeping the common URL clean.
  const sizeParam = Number(searchParams.get('size'));
  const pageSize = PAGE_SIZE_OPTIONS.includes(sizeParam) ? sizeParam : DEFAULT_PAGE_SIZE;
  const pageParam = Number(searchParams.get('page'));
  const page = Number.isInteger(pageParam) && pageParam >= 1 ? pageParam : 1;

  // Filter/search/sort changes must land back on page one (the old offset is
  // meaningless for a different result set). The URL-owned filters fold this
  // into their own setSearchParams call; the state-owned ones call this.
  const resetPage = useCallback(() => {
    setSearchParams(
      (prev) => {
        if (!prev.has('page')) return prev;
        const nextParams = new URLSearchParams(prev);
        nextParams.delete('page');
        return nextParams;
      },
      { replace: true },
    );
  }, [setSearchParams]);

  const paginationItemLabels = (type: 'first' | 'last' | 'next' | 'previous') => {
    switch (type) {
      case 'first':
        return t('contacts.pagination.first');
      case 'last':
        return t('contacts.pagination.last');
      case 'next':
        return t('contacts.pagination.next');
      default:
        return t('contacts.pagination.previous');
    }
  };

  const goToPage = (nextPage: number, replace = false) => {
    setSearchParams(
      (prev) => {
        const nextParams = new URLSearchParams(prev);
        if (nextPage <= 1) nextParams.delete('page');
        else nextParams.set('page', String(nextPage));
        return nextParams;
      },
      { replace },
    );
  };

  const changePageSize = (nextSize: number) => {
    setSearchParams(
      (prev) => {
        const nextParams = new URLSearchParams(prev);
        nextParams.delete('page');
        if (nextSize === DEFAULT_PAGE_SIZE) nextParams.delete('size');
        else nextParams.set('size', String(nextSize));
        return nextParams;
      },
      { replace: true },
    );
  };

  // Issue #173/#3255: "Favorites only" is URL-owned like the contact-info
  // toggle, so the count pills can toggle it and a shared link reproduces the
  // sender's view. Only `true` enables either flag.
  const showFavorites = searchParams.get('favorites') === 'true';
  // #1788 (supersedes T103's default-on filter): the list shows every contact
  // by default, matching Android; "Only with contact info" opts into the T103
  // filter. The URL's ?has_contact_info= param still owns the choice (only
  // `true` turns the filter on; absent and `false` both show everyone, so old
  // `has_contact_info=false` links keep working), so it survives a reload and a
  // shared link reproduces what the sender saw -- the T77 pattern.
  const hasContactInfo = searchParams.get('has_contact_info') === 'true';

  // One URL write for both quick filters: the pill row can change either or
  // both at once (All clears both), and two sequential setSearchParams calls
  // would race over the same previous location.
  const setQuickFilters = useCallback(
    (nextFavorites: boolean, nextHasContactInfo: boolean) => {
      setSearchParams(
        (prev) => {
          const nextParams = new URLSearchParams(prev);
          if (nextFavorites) nextParams.set('favorites', 'true');
          else nextParams.delete('favorites');
          if (nextHasContactInfo) nextParams.set('has_contact_info', 'true');
          else nextParams.delete('has_contact_info');
          nextParams.delete('page');
          return nextParams;
        },
        { replace: true },
      );
    },
    [setSearchParams],
  );

  const setShowFavorites = (next: boolean) => setQuickFilters(next, hasContactInfo);
  const toggleHasContactInfo = (checked: boolean) => setQuickFilters(showFavorites, checked);

  // N5 multi-select: keyed by Contact.VCardUID. Selection is per page (#2188):
  // moving to another page or size clears it (see the effect below), because
  // bulk actions and merge resolve rows from the loaded page. Selection across
  // pages is #2197's call.
  const [selectedUids, setSelectedUids] = useState<Set<string>>(new Set());
  const [bulkBusy, setBulkBusy] = useState(false);
  const [editFieldsOpen, setEditFieldsOpen] = useState(false);
  const [fieldDefinitions, setFieldDefinitions] = useState<FieldDefinition[]>([]);

  // #211: announce the selection count, including on clear (0 selected) --
  // the bulk action bar otherwise appears/disappears silently.
  useEffect(() => {
    announce(t('bulk.selected', { count: selectedUids.size }));
  }, [selectedUids, announce, t]);

  // Selection is meaningless once the visible set changes underneath it — a
  // filter/search/archived change swaps `contacts` for an unrelated page,
  // so a stale selection would let a bulk action (including delete) run
  // against contacts the user can no longer see. Clear it here rather than
  // in useContacts, which has no concept of selection. Sort is deliberately
  // NOT a dependency (T77): changing the order changes which page a contact
  // is on, not which contacts are selected — clearing on a sort would throw
  // away a valid selection for no reason. T103: toggling the contact-info
  // filter is a selection-clearing change too (its trap calls it out
  // explicitly).
  useEffect(() => {
    setSelectedUids(new Set());
  }, [searchQuery, selectedCircle, showArchived, showFavorites, hasContactInfo, page, pageSize]);

  // T77 sort control: the URL's ?sort= and ?order= params own the list order
  // (same persistence mechanism as T86's ?search=). The web client opts into
  // name (alphabetical) as its default; the server keeps updated_at for
  // existing API consumers. The Select below encodes both dimensions in one
  // "sort:order" value.
  const sort = searchParams.get('sort') === 'updated_at' ? 'updated_at' : 'name';
  // Direction default follows the sort key's natural expectation: name opens
  // A→Z, recently-edited opens newest-first (matching the server's desc
  // default) — only relevant for a hand-crafted URL, since the Select below
  // always writes both params together.
  const orderParam = searchParams.get('order');
  const order =
    orderParam === 'desc' || orderParam === 'asc' ? orderParam : sort === 'name' ? 'asc' : 'desc';

  const setSortSelection = (value: string) => {
    const [nextSort, nextOrder] = value.split(':');
    setSearchParams(
      (prev) => {
        const nextParams = new URLSearchParams(prev);
        nextParams.set('sort', nextSort);
        nextParams.set('order', nextOrder);
        nextParams.delete('page');
        return nextParams;
      },
      { replace: true },
    );
  };

  // --- Issue #3835: saved contact-list views -------------------------------

  const isSavedViewActive = (view: SavedContactView) =>
    view.circle === selectedCircle &&
    view.favorites === showFavorites &&
    view.has_contact_info === hasContactInfo &&
    view.include_archived === showArchived &&
    view.sort === sort &&
    view.order === order &&
    (view.search || '') === searchQuery;

  const applySavedView = (view: SavedContactView) => {
    let circle = view.circle;
    let pendingCircle: string | null = null;
    if (circle && circlesLoading) {
      // Wait for the circles fetch before choosing the select value; setting
      // an unknown option while loading would both warn and query the wrong
      // filter if the circle turns out to be deleted.
      pendingCircle = circle;
      circle = '';
    } else if (circle && !circles.some((c) => c.name === circle)) {
      setSavedViewNotice(t('contacts.savedViews.missingCircle', { name: circle }));
      circle = '';
    } else {
      setSavedViewNotice(null);
    }
    setPendingSavedCircle(pendingCircle);

    setSelectedCircle(circle);
    setShowArchived(view.include_archived);
    setSearchParams(
      (prev) => {
        const nextParams = new URLSearchParams(prev);
        if (view.search) nextParams.set('search', view.search);
        else nextParams.delete('search');
        if (view.favorites) nextParams.set('favorites', 'true');
        else nextParams.delete('favorites');
        if (view.has_contact_info) nextParams.set('has_contact_info', 'true');
        else nextParams.delete('has_contact_info');
        nextParams.set('sort', view.sort);
        nextParams.set('order', view.order);
        nextParams.delete('page');
        return nextParams;
      },
      { replace: true },
    );
  };

  // If the circles list was still loading when the view was applied, check the
  // saved circle once it lands: a deleted circle is dropped with the same
  // notice rather than leaving the list silently empty.
  useEffect(() => {
    if (!pendingSavedCircle || circlesLoading) return;
    if (circles.some((c) => c.name === pendingSavedCircle)) {
      setSelectedCircle(pendingSavedCircle);
      setSavedViewNotice(null);
    } else {
      setSelectedCircle('');
      setSavedViewNotice(t('contacts.savedViews.missingCircle', { name: pendingSavedCircle }));
    }
    setPendingSavedCircle(null);
  }, [pendingSavedCircle, circlesLoading, circles, t]);

  const openSaveViewDialog = () => {
    setSavedViewName('');
    setSavedViewError(null);
    setSavedViewDialog({ mode: 'create' });
  };

  const openRenameViewDialog = (view: SavedContactView) => {
    setSavedViewMenu(null);
    setSavedViewName(view.name);
    setSavedViewError(null);
    setSavedViewDialog({ mode: 'rename', view });
  };

  const closeSavedViewDialog = () => {
    if (savedViewSaving) return;
    setSavedViewDialog(null);
    setSavedViewError(null);
  };

  const handleSaveView = async () => {
    if (!savedViewDialog) return;
    const name = savedViewName.trim();
    if (!name) return;
    setSavedViewSaving(true);
    setSavedViewError(null);
    try {
      if (savedViewDialog.mode === 'create') {
        const input: SavedContactViewInput = {
          name,
          search: searchQuery,
          circle: selectedCircle,
          favorites: showFavorites,
          has_contact_info: hasContactInfo,
          include_archived: showArchived,
          sort: sort as SavedContactView['sort'],
          order: order as SavedContactView['order'],
        };
        const created = await createSavedContactView(input);
        setSavedViews((prev) =>
          [...prev.filter((v) => v.id !== created.id), created].sort((a, b) =>
            a.name.localeCompare(b.name),
          ),
        );
      } else {
        const existing = savedViewDialog.view;
        const updated = await updateSavedContactView(existing.id, {
          name,
          search: existing.search,
          circle: existing.circle,
          favorites: existing.favorites,
          has_contact_info: existing.has_contact_info,
          include_archived: existing.include_archived,
          sort: existing.sort,
          order: existing.order,
        });
        setSavedViews((prev) =>
          prev
            .map((v) => (v.id === updated.id ? updated : v))
            .sort((a, b) => a.name.localeCompare(b.name)),
        );
      }
      setSavedViewDialog(null);
    } catch (err) {
      setSavedViewError(getErrorMessageOr(err, t('contacts.savedViews.saveFailed')));
    } finally {
      setSavedViewSaving(false);
    }
  };

  const handleDeleteView = async (view: SavedContactView) => {
    setSavedViewMenu(null);
    try {
      await deleteSavedContactView(view.id);
      setSavedViews((prev) => prev.filter((v) => v.id !== view.id));
    } catch (err) {
      showError(getErrorMessageOr(err, t('contacts.savedViews.deleteFailed')));
    }
  };

  // #2188: the list asks the server for `limit` rows at `offset` (the sort's
  // (key, id) order) plus the exact filtered total, so the pager can show page
  // numbers and a count. The cursor API itself is unchanged for other clients.
  const contactParams = useMemo(
    () => ({
      limit: pageSize,
      offset: (page - 1) * pageSize,
      includeTotal: true,
      search: searchQuery,
      circle: selectedCircle,
      sort: sort as 'updated_at' | 'name',
      order: order as 'asc' | 'desc',
      includeArchived: showArchived,
      favorites: showFavorites,
      hasContactInfo,
    }),
    [
      searchQuery,
      selectedCircle,
      showArchived,
      showFavorites,
      sort,
      order,
      hasContactInfo,
      page,
      pageSize,
    ],
  );

  // Use custom hook for fetching contacts
  const { contacts, total, hiddenCount, loading, error, refetch, setContacts } =
    useContacts(contactParams);

  // Issue #3255: quick-filter pill counts. They depend only on the base
  // search/circle/archive scope, not on which quick filter is applied, so
  // toggling a pill never refetches them; the hook's stale guard covers
  // rapid search changes. While loading or after an error the pills render
  // without a number, never a stale one.
  const {
    counts: contactCounts,
    loading: countsLoading,
    error: countsError,
    refetch: refetchCounts,
  } = useContactCounts({
    search: searchQuery,
    circle: selectedCircle,
    includeArchived: showArchived,
  });
  const visibleCounts = countsLoading || countsError ? undefined : contactCounts;

  // A link past the end (contacts deleted since it was shared) fetches an
  // empty page; land on the last real page instead of an empty list.
  useEffect(() => {
    if (loading || total === undefined || contacts.length > 0 || page <= 1) return;
    goToPage(Math.max(1, Math.ceil(total / pageSize)), true);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [loading, total, contacts.length, page, pageSize]);

  // #211: result-count announcement, once per settled fetch (not per
  // keystroke -- `loading` only flips false after the debounced search in
  // useContacts' own fetch settles).
  useEffect(() => {
    if (!loading) announce(t('common.resultsCount', { count: contacts.length }));
  }, [loading, contacts.length, announce, t]);

  // Derived flags for the merged search surfaces (T86).
  const searchActive = searchQuery.trim().length >= 2;
  // Discard a stale /search result: useSearch keeps the previous query's
  // result until the new one lands, so without this the notes/activities
  // section would render the old query's hits against the new query's cards.
  const crossResultMatches = searchResult !== null && searchResult.query === searchQuery;
  const crossEmpty =
    crossResultMatches &&
    (searchResult.notes || []).length === 0 &&
    (searchResult.activities || []).length === 0;
  const showNoResults = searchActive && !loading && contacts.length === 0 && crossEmpty;

  // #3164: the first-run empty state, only when nothing narrows the list (a
  // search or filter with no matches is a different state). A new account is
  // never literally empty -- it holds the user's own "Me" card -- so that card
  // alone counts as empty and the explanation renders below it.
  const selfContactUid = getCachedSelfContactVCardUID();
  const onlySelfOrNone =
    total === 0 ||
    (total === 1 &&
      contacts.length === 1 &&
      !!selfContactUid &&
      contacts[0].uid === selfContactUid);
  const showEmptyState =
    !loading &&
    !error &&
    onlySelfOrNone &&
    searchQuery.trim() === '' &&
    !selectedCircle &&
    !showArchived &&
    !showFavorites &&
    !hasContactInfo;

  // Fetch enabled contact fields
  useEffect(() => {
    const fetchData = async () => {
      try {
        const user = await getCurrentUser();
        setEnabledFields(resolveEnabledFields(user.enabled_contact_fields));
      } catch (err) {
        console.error('Error fetching enabled contact fields:', err);
      }
    };
    void fetchData();
  }, []);

  // Clear the circle filter chip → list refetches automatically via contactParams.
  const clearCircle = useCallback(() => {
    setSelectedCircle('');
    resetPage();
  }, [resetPage]);

  const handleContactAdded = (contactId: number) => {
    void navigate(`/contacts/${contactId}`);
  };

  const handleImportComplete = async () => {
    await Promise.all([refetch(), refreshCircles(), refetchCounts()]);
  };

  // --- N5 selection --------------------------------------------------------

  const isSelected = useCallback(
    (uid: string | undefined) => !!uid && selectedUids.has(uid),
    [selectedUids],
  );
  const allSelected = contacts.length > 0 && contacts.every((c) => isSelected(c.uid));

  const toggleSelect = (uid: string | undefined) => {
    if (!uid) return;
    setSelectedUids((prev) => {
      const next = new Set(prev);
      if (next.has(uid)) next.delete(uid);
      else next.add(uid);
      return next;
    });
  };

  const toggleSelectAll = () => {
    const loaded = contacts.map((c) => c.uid).filter(Boolean) as string[];
    if (allSelected) {
      setSelectedUids(new Set());
    } else {
      setSelectedUids((prev) => new Set([...prev, ...loaded]));
    }
  };

  const clearSelection = () => setSelectedUids(new Set());

  // --- Issue #173: favorite toggle ------------------------------------------

  // Toggles a single row's favorite flag. The optimistic flip keeps the star
  // responsive; on failure the page refetches so the server state wins and
  // the icon can't silently disagree with the database. Under the
  // favorites-only lens, unfavoriting removes the row from the view (it no
  // longer matches the filter) rather than leaving an empty star behind.
  const handleToggleFavorite = async (contact: Contact) => {
    const wasFavorite = !!contact.is_favorite;
    setContacts((prev) =>
      prev.map((c) => (c.uid === contact.uid ? { ...c, is_favorite: !wasFavorite } : c)),
    );
    try {
      const updated = wasFavorite
        ? await unfavoriteContact(contact.ID)
        : await favoriteContact(contact.ID);
      if (showFavorites && !updated.is_favorite) {
        setContacts((prev) => prev.filter((c) => c.uid !== contact.uid));
      } else {
        setContacts((prev) =>
          prev.map((c) => (c.uid === contact.uid ? { ...c, is_favorite: updated.is_favorite } : c)),
        );
      }
      // The All/Favorites counts change with the star even though the list's
      // filter did not.
      await refetchCounts();
    } catch {
      window.alert(t('contacts.favoriteError'));
      await Promise.all([refetch(), refetchCounts()]);
    }
  };

  // --- N5 bulk actions -----------------------------------------------------

  const handleBulk = async (
    action: BulkAction,
    circleId?: string,
    tagId?: string,
    fields?: BulkFieldsPayload,
  ) => {
    if (selectedUids.size === 0) return;
    setBulkBusy(true);
    try {
      const result = await runBulkOperation({
        action,
        vcard_uids: Array.from(selectedUids),
        circle_id: circleId,
        tag_id: tagId,
        ...fields,
      });
      if (result.failed > 0) {
        // Partial success: surface the counts so nothing failed silently.
        window.alert(
          t('bulk.resultFailure', {
            total: result.total,
            succeeded: result.succeeded,
            failed: result.failed,
          }),
        );
      }
      setSelectedUids(new Set());
      await Promise.all([refetch(), refreshCircles(), refreshTags(), refetchCounts()]);
    } catch {
      window.alert(t('bulk.resultError'));
    } finally {
      setBulkBusy(false);
    }
  };

  const handleBulkDelete = () => {
    if (selectedUids.size === 0) return Promise.resolve();
    // Bulk delete is the most destructive action in the app — require a real
    // confirmation naming the count before anything happens.
    if (!window.confirm(t('bulk.deleteConfirm', { count: selectedUids.size })))
      return Promise.resolve();
    return handleBulk('delete');
  };

  const handleAddCircle = (circleId: string) => handleBulk('add_circle', circleId);
  const handleRemoveCircle = (circleId: string) => handleBulk('remove_circle', circleId);
  const handleAddTag = (tagId: string) => handleBulk('add_tag', undefined, tagId);
  const handleRemoveTag = (tagId: string) => handleBulk('remove_tag', undefined, tagId);
  const handleArchive = () => handleBulk('archive');
  const handleUnarchive = () => handleBulk('unarchive');

  // Issue #1996: bulk "Edit fields". Custom-field definitions load lazily
  // when the dialog opens, so the list page never pays for them otherwise.
  const openEditFields = () => {
    setEditFieldsOpen(true);
    getFieldDefinitions()
      .then((res) =>
        // Only contact-targeted definitions apply to a contact (ADR 0043 widened
        // the target to organisation/place/pet, edited on the entity's page).
        setFieldDefinitions(
          res.field_definitions.filter((d) => (d.target ?? 'contact') === 'contact'),
        ),
      )
      .catch(() => setFieldDefinitions([]));
  };
  const submitEditFields = async (payload: BulkFieldsPayload) => {
    await handleBulk('update_fields', undefined, undefined, payload);
    setEditFieldsOpen(false);
  };

  // --- T92 bulk merge ------------------------------------------------------

  const handleBulkMerge = () => {
    // The button only enables at two or more selected, but the selection is
    // keyed by uid and the rows carry it -- resolve defensively. A selection
    // can outlive the rows it points at: a sort change deliberately keeps the
    // selection (T77) while the refetched page may not carry all of it, so
    // `contacts` can hold fewer than both. A silent no-op on an enabled
    // button is exactly the failure this codebase avoids -- say so and clear
    // the stale selection so the user can pick a fresh pair.
    const selectedContacts = contacts.filter((c) => !!c.uid && selectedUids.has(c.uid));
    if (selectedContacts.length < 2 || selectedContacts.length !== selectedUids.size) {
      window.alert(t('bulk.mergeSelectionStale'));
      setSelectedUids(new Set());
      return;
    }
    if (selectedContacts.length === 2) {
      setMergePair({ a: selectedContacts[0], b: selectedContacts[1] });
    } else {
      setMergeGroup(selectedContacts);
    }
  };

  // The group flow ends once, with how many merges were committed. Refetch
  // and clear the selection only when something actually merged.
  const handleMergeGroupFinished = async (mergedCount: number, survivor?: Contact) => {
    setMergeGroup(null);
    // BulkMergeDialog always names the survivor when it committed a merge.
    if (mergedCount > 0) await handleMerged(survivor as Contact, mergedCount + 1);
  };

  const handleMergeClosed = () => setMergePair(null);

  // #2688: after a merge the dialog and the selection are gone, so focus would fall to <body>.
  // Move it to the surviving contact's row (its select checkbox is the row's first focusable
  // control) once the refetched list has rendered. If the survivor is not on this page, nothing
  // is focused. A merge cannot be undone, so there is no Undo to offer.
  const [focusSurvivorId, setFocusSurvivorId] = useState<number | null>(null);
  useEffect(() => {
    if (focusSurvivorId === null) return;
    document
      .querySelector<HTMLElement>(`[data-contact-id="${focusSurvivorId}"] input[type="checkbox"]`)
      ?.focus();
    setFocusSurvivorId(null);
  }, [focusSurvivorId]);

  const handleMerged = async (survivor: Contact, total: number) => {
    // T92 step 4: the loser is gone and the survivor gained its
    // circles/tags — refetch so a stale row (or stale membership chips)
    // can't linger, and clear the selection pointing at the dead contact
    // (the same class of bug as T94/T95).
    setMergePair(null);
    setSelectedUids(new Set());
    await Promise.all([refetch(), refreshCircles(), refreshTags(), refetchCounts()]);
    setFocusSurvivorId(survivor.ID);
    // #2688: say what happened, naming the contact that was kept.
    showSuccess(
      t('bulk.mergeDone', {
        count: total,
        name: [survivor.firstname, survivor.lastname].filter(Boolean).join(' ').trim(),
      }),
    );
  };

  // The five list-lens controls. Rendered inline in the toolbar from `sm` up
  // and inside the Filters dialog on phones (#1788), so the markup (and its
  // accessible names) is the same in both places.
  const filterControls = (
    <>
      <FormControl sx={{ minWidth: 180 }} size="small" fullWidth={phone}>
        <InputLabel id="circle-select-label">{t('contacts.filterByCircle')}</InputLabel>
        <Select
          labelId="circle-select-label"
          value={selectedCircle}
          label={t('contacts.filterByCircle')}
          onChange={(e) => {
            setSelectedCircle(e.target.value);
            resetPage();
          }}
        >
          <MenuItem value="">{t('contacts.allCircles')}</MenuItem>
          {circles.map((c) => (
            <MenuItem key={c.id} value={c.name}>
              {c.name}
            </MenuItem>
          ))}
        </Select>
      </FormControl>
      <FormControl sx={{ minWidth: 220 }} size="small" fullWidth={phone}>
        <InputLabel id="sort-select-label">{t('contacts.sortBy')}</InputLabel>
        <Select
          labelId="sort-select-label"
          value={`${sort}:${order}`}
          label={t('contacts.sortBy')}
          onChange={(e) => setSortSelection(e.target.value)}
        >
          <MenuItem value="name:asc">{t('contacts.sortNameAsc')}</MenuItem>
          <MenuItem value="name:desc">{t('contacts.sortNameDesc')}</MenuItem>
          <MenuItem value="updated_at:desc">{t('contacts.sortUpdatedDesc')}</MenuItem>
          <MenuItem value="updated_at:asc">{t('contacts.sortUpdatedAsc')}</MenuItem>
        </Select>
      </FormControl>
      <FormControlLabel
        control={
          <Switch
            checked={showArchived}
            onChange={(e) => {
              setShowArchived(e.target.checked);
              resetPage();
            }}
            size="small"
          />
        }
        label={t('contacts.showArchived')}
        sx={{ whiteSpace: 'nowrap' }}
      />
      {/* Issue #173: favorites-only filter — mirror of the archived switch. */}
      <FormControlLabel
        control={
          <Switch
            checked={showFavorites}
            onChange={(e) => setShowFavorites(e.target.checked)}
            size="small"
          />
        }
        label={t('contacts.showFavorites')}
        sx={{ whiteSpace: 'nowrap' }}
      />
      {/* #1788: the contact-info filter is opt-in now (Android parity) -- the
          default list shows every contact. */}
      <FormControlLabel
        control={
          <Switch
            checked={hasContactInfo}
            onChange={(e) => toggleHasContactInfo(e.target.checked)}
            size="small"
          />
        }
        label={t('contacts.onlyWithContactInfo')}
        sx={{ whiteSpace: 'nowrap' }}
      />
    </>
  );

  // Non-default lenses currently applied, for the phone Filters button badge.
  const activeFilterCount =
    (selectedCircle ? 1 : 0) +
    (showArchived ? 1 : 0) +
    (showFavorites ? 1 : 0) +
    (hasContactInfo ? 1 : 0) +
    (sort !== 'name' || order !== 'asc' ? 1 : 0);

  return (
    <Box sx={{ maxWidth: 1200, mx: 'auto', mt: 2, p: 2, pb: { xs: 10, sm: 2 } }}>
      {/* #3048: the page's own actions sit in the header beside the <h1>, so
          they no longer read as filter controls; "Add contact" is the primary
          (filled) action. Phones keep the FAB + overflow menu (#1788). */}
      <PageHeader
        title={t('contacts.title')}
        sx={{ mb: 2 }}
        actions={
          <>
            <PeopleViewSwitcher current="list" />
            {!phone && (
              <>
                <Button
                  variant="outlined"
                  startIcon={<FileUploadIcon />}
                  onClick={() => setImportDialogOpen(true)}
                  sx={{ whiteSpace: 'nowrap' }}
                >
                  {t('contacts.import.button', 'Import')}
                </Button>
                <Button
                  variant="outlined"
                  startIcon={<DifferenceIcon />}
                  onClick={() => setReviewDuplicatesOpen(true)}
                  sx={{ whiteSpace: 'nowrap' }}
                >
                  {t('contacts.reviewDuplicates')}
                </Button>
                <Button
                  variant="contained"
                  color="primary"
                  startIcon={<PersonAddIcon />}
                  onClick={() => setAddDialogOpen(true)}
                  sx={{ whiteSpace: 'nowrap' }}
                >
                  {t('contacts.add.button')}
                </Button>
              </>
            )}
          </>
        }
      />
      {/* Issue #3835: saved views bar — below the People view switcher and
          above the filters/list, per ADR 0050 §2. */}
      <Box
        component="section"
        aria-label={t('contacts.savedViews.label')}
        sx={{
          display: 'flex',
          flexWrap: 'wrap',
          alignItems: 'center',
          gap: 1,
          mb: 1.5,
        }}
      >
        <Typography variant="subtitle2" sx={{ color: 'text.secondary', mr: 0.5 }}>
          {t('contacts.savedViews.label')}
        </Typography>
        {savedViews.map((view) => {
          const active = isSavedViewActive(view);
          return (
            <Box key={view.id} sx={{ display: 'flex', alignItems: 'center' }}>
              <Chip
                component="button"
                type="button"
                label={view.name}
                clickable
                color={active ? 'primary' : 'default'}
                variant={active ? 'filled' : 'outlined'}
                aria-pressed={active}
                onClick={() => applySavedView(view)}
                sx={{ minHeight: 36 }}
              />
              <IconButton
                size="small"
                aria-label={t('contacts.savedViews.actionsFor', { name: view.name })}
                aria-haspopup="menu"
                onClick={(e) => setSavedViewMenu({ anchor: e.currentTarget, view })}
              >
                <MoreVertIcon fontSize="small" />
              </IconButton>
            </Box>
          );
        })}
        <Button
          size="small"
          variant="outlined"
          startIcon={<BookmarkAddIcon />}
          onClick={openSaveViewDialog}
          sx={{ whiteSpace: 'nowrap' }}
        >
          {t('contacts.savedViews.saveCurrent')}
        </Button>
        <Menu
          anchorEl={savedViewMenu?.anchor ?? null}
          open={Boolean(savedViewMenu)}
          onClose={() => setSavedViewMenu(null)}
        >
          <MenuItem
            onClick={() => {
              if (savedViewMenu) openRenameViewDialog(savedViewMenu.view);
            }}
          >
            {t('contacts.savedViews.rename')}
          </MenuItem>
          <MenuItem
            onClick={() => {
              if (savedViewMenu) void handleDeleteView(savedViewMenu.view);
            }}
          >
            {t('contacts.savedViews.delete')}
          </MenuItem>
        </Menu>
      </Box>
      {savedViewNotice && (
        <Alert
          severity="warning"
          data-testid="saved-view-notice"
          onClose={() => setSavedViewNotice(null)}
          sx={{ mb: 1.5 }}
        >
          {savedViewNotice}
        </Alert>
      )}
      {/* T111: search, filters and bulk actions are pinned above the scrolling
          list. The sticky offset clears the fixed AppBar (the shared
          APP_BAR_HEIGHT), and the opaque background keeps scrolling cards from
          showing through. On a short viewport (a 400% zoom is a 320x256 CSS
          viewport) the bar plus this block would cover most of the screen and
          leave a focused control entirely behind it (WCAG 2.4.11, #3211), so
          below SHORT_VIEWPORT_MAX_HEIGHT it scrolls with the page instead. */}
      <Surface
        ref={setFilterBlock}
        data-testid="contacts-filter-block"
        sx={{
          position: 'sticky',
          top: APP_BAR_HEIGHT,
          [`@media (max-height: ${SHORT_VIEWPORT_MAX_HEIGHT_PX}px)`]: { position: 'static' },
          zIndex: 10,
          mb: 1.5,
        }}
      >
        <TextField
          label={t('contacts.searchPlaceholder')}
          value={searchInput}
          onChange={(e) => setSearchInput(e.target.value)}
          fullWidth
          size="small"
          sx={{ mb: 1.5 }}
          helperText={
            searchInput.trim().length === 1 ? t('contacts.searchMinLengthHint') : undefined
          }
          slotProps={{
            input: {
              startAdornment: (
                <InputAdornment position="start">
                  <SearchIcon />
                </InputAdornment>
              ),
              endAdornment: searchInput ? (
                <InputAdornment position="end">
                  <IconButton
                    size="small"
                    onClick={() => setSearchInput('')}
                    aria-label={t('contacts.searchClear')}
                  >
                    <ClearIcon fontSize="small" />
                  </IconButton>
                </InputAdornment>
              ) : undefined,
            },
          }}
        />
        {phone ? (
          <Box sx={{ display: 'flex', alignItems: 'center', gap: 1, mb: 1 }}>
            <Button
              variant="outlined"
              startIcon={<FilterListIcon />}
              onClick={() => setFiltersOpen(true)}
              sx={{ whiteSpace: 'nowrap' }}
            >
              {activeFilterCount > 0
                ? t('contacts.filters.buttonActive', {
                    count: activeFilterCount,
                  })
                : t('contacts.filters.button')}
            </Button>
            <Box sx={{ flexGrow: 1 }} />
            <IconButton
              aria-label={t('contacts.moreActions')}
              aria-haspopup="menu"
              aria-expanded={Boolean(moreAnchor)}
              onClick={(e) => setMoreAnchor(e.currentTarget)}
            >
              <MoreVertIcon />
            </IconButton>
            <Menu
              anchorEl={moreAnchor}
              open={Boolean(moreAnchor)}
              onClose={() => setMoreAnchor(null)}
            >
              <MenuItem
                onClick={() => {
                  setMoreAnchor(null);
                  setImportDialogOpen(true);
                }}
              >
                <ListItemIcon>
                  <FileUploadIcon fontSize="small" />
                </ListItemIcon>
                <ListItemText>{t('contacts.import.button', 'Import')}</ListItemText>
              </MenuItem>
              <MenuItem
                onClick={() => {
                  setMoreAnchor(null);
                  setReviewDuplicatesOpen(true);
                }}
              >
                <ListItemIcon>
                  <DifferenceIcon fontSize="small" />
                </ListItemIcon>
                <ListItemText>{t('contacts.reviewDuplicates')}</ListItemText>
              </MenuItem>
            </Menu>
          </Box>
        ) : (
          /* T110: a plain flex container with CSS `gap`, not Stack's
            margin-based spacing -- margin spacing leaves no cross-axis gap
            between *wrapped* flex lines, so the toolbar's buttons
            touched/overlapped when the row wrapped at mid widths. */
          <Box
            sx={{
              display: 'flex',
              flexDirection: 'row',
              alignItems: 'center',
              flexWrap: 'wrap',
              gap: 1.5,
              mb: 1.5,
            }}
          >
            {filterControls}
          </Box>
        )}
        {/* T103: disclose the filter so it never reads as silently
            lost data — a user who imported 500 contacts and sees 340 must be
            able to tell that the 160 were hidden, not deleted. */}
        {hasContactInfo && hiddenCount !== undefined && hiddenCount > 0 && (
          <Typography
            variant="body2"
            sx={{
              color: 'text.secondary',
              mb: 1,
            }}
          >
            {t('contacts.hiddenContactable', { count: hiddenCount })}
          </Typography>
        )}
        {selectedCircle && (
          <Surface
            variant="inset"
            sx={{
              mb: 1.5,
              display: 'flex',
              alignItems: 'center',
              gap: 1,
              flexWrap: 'wrap',
            }}
          >
            <Chip label={selectedCircle} size="small" onDelete={clearCircle} />
          </Surface>
        )}
        <BulkActionsBar
          selectedCount={selectedUids.size}
          loadedCount={contacts.length}
          allSelected={allSelected}
          circles={circles}
          tags={tags}
          busy={bulkBusy}
          onSelectAll={toggleSelectAll}
          onClear={clearSelection}
          onAddCircle={handleAddCircle}
          onRemoveCircle={handleRemoveCircle}
          onAddTag={handleAddTag}
          onRemoveTag={handleRemoveTag}
          onArchive={handleArchive}
          onUnarchive={handleUnarchive}
          onEditFields={openEditFields}
          onMerge={handleBulkMerge}
          onDelete={handleBulkDelete}
        />
        {editFieldsOpen && (
          <BulkEditFieldsDialog
            open
            selectedCount={selectedUids.size}
            busy={bulkBusy}
            fieldDefinitions={fieldDefinitions}
            onClose={() => setEditFieldsOpen(false)}
            onSubmit={(payload) => void submitEditFields(payload)}
          />
        )}
      </Surface>
      {/* Issue #3255: count-bearing quick filters above the list. They toggle
          the existing favorites / has_contact_info state (no new filter
          state); All clears both. Counts are omitted while loading or after
          an error, and a zero count is disabled but still shows 0 so an empty
          result is legible. */}
      <Box
        data-testid="contact-count-pills"
        sx={{ display: 'flex', flexWrap: 'wrap', alignItems: 'center', gap: 1, mb: 1.5 }}
      >
        <Chip
          component="button"
          type="button"
          data-testid="contact-count-pill-all"
          label={
            visibleCounts
              ? t('contacts.countPill.all', { count: visibleCounts.all })
              : t('contacts.countPill.all')
          }
          onClick={() => setQuickFilters(false, false)}
          aria-pressed={!showFavorites && !hasContactInfo}
          disabled={visibleCounts?.all === 0}
          sx={{ minHeight: 44 }}
        />
        <Chip
          component="button"
          type="button"
          data-testid="contact-count-pill-favorites"
          label={
            visibleCounts
              ? t('contacts.countPill.favorites', { count: visibleCounts.favorites })
              : t('contacts.countPill.favorites')
          }
          onClick={() => setShowFavorites(!showFavorites)}
          aria-pressed={showFavorites}
          disabled={visibleCounts?.favorites === 0}
          sx={{ minHeight: 44 }}
        />
        <Chip
          component="button"
          type="button"
          data-testid="contact-count-pill-has-contact-info"
          label={
            visibleCounts
              ? t('contacts.countPill.hasContactInfo', {
                  count: visibleCounts.has_contact_info,
                })
              : t('contacts.countPill.hasContactInfo')
          }
          onClick={() => toggleHasContactInfo(!hasContactInfo)}
          aria-pressed={hasContactInfo}
          disabled={visibleCounts?.has_contact_info === 0}
          sx={{ minHeight: 44 }}
        />
      </Box>
      {error && contacts.length === 0 && !loading ? (
        // A failed first-page fetch used to render as a silently empty list.
        // Say so, and offer a retry (issue #1478).
        <Alert
          severity="error"
          action={
            <Button color="inherit" size="small" onClick={() => void refetch()}>
              {t('common.tryAgain')}
            </Button>
          }
        >
          {error}
        </Alert>
      ) : loading && contacts.length === 0 ? (
        <ContactListSkeleton count={10} />
      ) : (
        <>
          <Stack spacing={2}>
            {contacts.map((contact) => (
              <Card
                key={contact.ID}
                data-testid="contact-card"
                data-contact-id={contact.ID}
                onClick={() => void navigate(`/contacts/${contact.ID}`)}
                sx={{
                  display: 'flex',
                  alignItems: 'center',
                  p: 1.5,
                  cursor: 'pointer',
                  textDecoration: 'none',
                  color: 'inherit',
                  bgcolor: contact.archived ? 'action.disabledBackground' : undefined,
                  '&:hover': {
                    bgcolor: 'action.hover',
                  },
                }}
              >
                <Checkbox
                  checked={isSelected(contact.uid)}
                  onClick={(e) => e.stopPropagation()}
                  onChange={(e) => {
                    e.stopPropagation();
                    toggleSelect(contact.uid);
                  }}
                  disabled={bulkBusy}
                  slotProps={{
                    input: {
                      'aria-label': t('bulk.selectContact', {
                        name: `${contact.firstname} ${contact.lastname}`.trim(),
                      }),
                    },
                  }}
                />
                {/* Issue #173: per-row favorite toggle. stopPropagation so the
                    star click never navigates into the detail page. */}
                <IconButton
                  size="small"
                  aria-label={
                    contact.is_favorite
                      ? t('contacts.unfavoriteContact', {
                          name: `${contact.firstname} ${contact.lastname}`.trim(),
                        })
                      : t('contacts.favoriteContact', {
                          name: `${contact.firstname} ${contact.lastname}`.trim(),
                        })
                  }
                  onClick={(e) => {
                    e.stopPropagation();
                    void handleToggleFavorite(contact);
                  }}
                  sx={{ mr: 0.5 }}
                >
                  {contact.is_favorite ? (
                    <StarIcon fontSize="small" sx={{ color: 'warning.main' }} />
                  ) : (
                    <StarBorderIcon fontSize="small" />
                  )}
                </IconButton>
                <ContactAvatar
                  photo={contact.photo_thumbnail}
                  firstname={contact.firstname}
                  lastname={contact.lastname}
                  seed={String(contact.ID)}
                  sx={{
                    width: 48,
                    height: 48,
                    mr: 1.5,
                  }}
                />
                <Box sx={{ flex: 1 }}>
                  <Box sx={{ display: 'flex', alignItems: 'center', gap: 1 }}>
                    {/* #2536: names and contact details are data the user
                        entered; the pseudo-locale pass must not read them as
                        hardcoded English UI copy. */}
                    <Typography variant="body1" data-user-content sx={{ fontWeight: 500 }}>
                      {[
                        contact.firstname,
                        contact.nickname && `"${contact.nickname}"`,
                        contact.lastname,
                      ]
                        .filter(Boolean)
                        .join(' ')}
                    </Typography>
                    {contact.archived && (
                      <Chip
                        label={t('contacts.archived')}
                        size="small"
                        color="default"
                        sx={{ height: 20, fontSize: '0.7rem' }}
                      />
                    )}
                  </Box>
                  {/* #1788: from `md` up there is room for the primary email and
                      phone under the name (Android shows email · phone). */}
                  {(contact.email || contact.phone) && (
                    <Typography
                      variant="body2"
                      noWrap
                      data-user-content
                      sx={{
                        display: { xs: 'none', md: 'block' },
                        color: 'text.secondary',
                      }}
                    >
                      {[contact.email, contact.phone].filter(Boolean).join(' · ')}
                    </Typography>
                  )}
                  <Stack
                    direction="row"
                    spacing={0.5}
                    sx={{
                      mt: 0.5,
                      flexWrap: 'wrap',
                      gap: 0.5,
                    }}
                  >
                    {(circleNamesByUid.get(contact.uid || '') || []).map((name: string) => (
                      <Chip
                        key={`${contact.ID}-${name}`}
                        label={name}
                        size="small"
                        variant="outlined"
                        clickable
                        onClick={(e) => {
                          e.preventDefault();
                          e.stopPropagation();
                          setSelectedCircle(name);
                        }}
                        sx={{ height: 20, fontSize: '0.75rem' }}
                      />
                    ))}
                    {/* Tags (md+ only, like the email/phone line): plain labels,
                        visually distinct from the clickable circle chips. */}
                    {(tagNamesByUid.get(contact.uid || '') || []).map((name: string) => (
                      <Chip
                        key={`${contact.ID}-tag-${name}`}
                        label={name}
                        size="small"
                        sx={{
                          height: 20,
                          fontSize: '0.75rem',
                          display: { xs: 'none', md: 'inline-flex' },
                        }}
                      />
                    ))}
                  </Stack>
                </Box>
              </Card>
            ))}
          </Stack>
          {showEmptyState && (
            // #3164: an account with no contacts and no filters used to render
            // nothing here. Explain the page and repeat the Add Contact action.
            <Surface
              data-testid="contacts-empty"
              sx={{
                p: 4,
                mt: 2,
                textAlign: 'center',
                display: 'flex',
                flexDirection: 'column',
                alignItems: 'center',
                gap: 2,
              }}
            >
              <Typography variant="body1" sx={{ color: 'text.secondary' }}>
                {t('contacts.empty')}
              </Typography>
              <Button
                variant="contained"
                startIcon={<PersonAddIcon />}
                onClick={() => setAddDialogOpen(true)}
                sx={{ minHeight: 44 }}
              >
                {t('contacts.add.addFirstContact')}
              </Button>
            </Surface>
          )}
          {showNoResults && (
            <Typography
              variant="body2"
              sx={{
                color: 'text.secondary',
                mt: 2,
              }}
            >
              {t('contacts.searchNoResults', { query: searchQuery })}
            </Typography>
          )}
          {total !== undefined && total > 0 && (
            <TablePagination
              component="div"
              count={total}
              page={Math.min(page - 1, Math.max(0, Math.ceil(total / pageSize) - 1))}
              rowsPerPage={pageSize}
              rowsPerPageOptions={PAGE_SIZE_OPTIONS}
              showFirstButton
              showLastButton
              onPageChange={(_, nextPage) => goToPage(nextPage + 1)}
              onRowsPerPageChange={(e) => changePageSize(Number(e.target.value))}
              labelRowsPerPage={t('contacts.pagination.rowsPerPage')}
              labelDisplayedRows={({ from, to, count }) =>
                t('contacts.pagination.displayedRows', {
                  from,
                  to,
                  total: count,
                })
              }
              getItemAriaLabel={(type) => paginationItemLabels(type)}
              slotProps={{
                select: {
                  SelectDisplayProps: {
                    'aria-label': t('contacts.pagination.rowsPerPage'),
                  },
                },
              }}
            />
          )}
        </>
      )}
      {searchActive && (
        <SearchNotesActivities
          query={searchQuery}
          result={crossResultMatches ? searchResult : null}
          onOpenContact={(id) => void navigate(`/contacts/${id}`)}
        />
      )}
      {phone && (
        <>
          <Fab
            color="primary"
            aria-label={t('contacts.add.button')}
            onClick={() => setAddDialogOpen(true)}
            sx={{ position: 'fixed', right: 16, bottom: 16, zIndex: 10 }}
          >
            <PersonAddIcon />
          </Fab>
          <Dialog
            open={filtersOpen}
            onClose={() => setFiltersOpen(false)}
            fullWidth
            maxWidth="xs"
            aria-labelledby="contacts-filters-title"
          >
            <DialogTitle id="contacts-filters-title">{t('contacts.filters.title')}</DialogTitle>
            <DialogContent>
              <Box
                sx={{
                  display: 'flex',
                  flexDirection: 'column',
                  gap: 1.5,
                  pt: 1,
                }}
              >
                {filterControls}
              </Box>
            </DialogContent>
            <DialogActions>
              <Button onClick={() => setFiltersOpen(false)}>{t('contacts.filters.done')}</Button>
            </DialogActions>
          </Dialog>
        </>
      )}
      <AddContactDialog
        open={addDialogOpen}
        onClose={() => setAddDialogOpen(false)}
        onContactAdded={handleContactAdded}
        availableCircles={circles}
        availableTags={tags}
        enabledFields={enabledFields}
      />
      <ImportContactsDialog
        open={importDialogOpen}
        onClose={() => setImportDialogOpen(false)}
        onImportComplete={() => void handleImportComplete()}
      />
      <ReviewDuplicatesDialog
        open={reviewDuplicatesOpen}
        onClose={() => setReviewDuplicatesOpen(false)}
      />
      {mergeGroup && (
        <BulkMergeDialog open contacts={mergeGroup} onFinish={handleMergeGroupFinished} />
      )}
      {mergePair && (
        <MergeContactsDialog
          open
          onClose={handleMergeClosed}
          onMerged={(keeperId) =>
            handleMerged(mergePair.a.ID === keeperId ? mergePair.a : mergePair.b, 2)
          }
          pair={mergePair}
        />
      )}
      <Dialog
        open={savedViewDialog !== null}
        onClose={closeSavedViewDialog}
        fullWidth
        maxWidth="xs"
      >
        <DialogTitle>
          {savedViewDialog?.mode === 'rename'
            ? t('contacts.savedViews.renameTitle')
            : t('contacts.savedViews.saveCurrent')}
        </DialogTitle>
        <DialogContent>
          <TextField
            margin="dense"
            fullWidth
            size="small"
            label={t('contacts.savedViews.nameLabel')}
            value={savedViewName}
            onChange={(e) => {
              setSavedViewName(e.target.value);
              setSavedViewError(null);
            }}
            error={Boolean(savedViewError)}
            helperText={savedViewError ?? undefined}
            slotProps={{ htmlInput: { maxLength: 100 } }}
            onKeyDown={(e) => {
              if (e.key === 'Enter' && savedViewName.trim() && !savedViewSaving) {
                e.preventDefault();
                void handleSaveView();
              }
            }}
          />
        </DialogContent>
        <DialogActions>
          <Button onClick={closeSavedViewDialog}>{t('contacts.savedViews.cancel')}</Button>
          <Button
            variant="contained"
            onClick={() => void handleSaveView()}
            disabled={!savedViewName.trim() || savedViewSaving}
          >
            {t('contacts.savedViews.save')}
          </Button>
        </DialogActions>
      </Dialog>
    </Box>
  );
}
