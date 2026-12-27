import {
  Alert,
  Autocomplete,
  Box,
  Card,
  CircularProgress,
  FormControl,
  FormControlLabel,
  InputLabel,
  LinearProgress,
  MenuItem,
  Select,
  type SelectChangeEvent,
  Switch,
  TextField,
  useMediaQuery,
  useTheme,
} from '@mui/material';
import { useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router';
import { type Activity, deleteActivity, getActivity, updateActivity } from './api/activities';
import { type Contact, getAllContacts } from './api/contacts';
import EditTimelineItemDialog from './components/EditTimelineItemDialog';
import NetworkGraph from './components/NetworkGraph';
import NetworkLegend from './components/NetworkLegend';
import NetworkListView from './components/NetworkListView';
import PageHeader from './components/PageHeader';
import PeopleViewSwitcher from './components/PeopleViewSwitcher';
import { useCircles } from './hooks/useCircles';
import { useDocumentTitle } from './hooks/useDocumentTitle';
import { useGraph } from './hooks/useGraph';
import { useRecordConflict } from './hooks/useRecordConflict';
import { dropStaleCircleFilter, loadNetworkFilters, saveNetworkFilters } from './networkFilters';
import type { GraphNode } from './types/graph';
import { activityDay, activityEndForUpdate, endDateFieldError } from './utils/activityRange';
import { computeFilteredGraphData } from './utils/networkGraphData';

export default function NetworkPage() {
  const { t } = useTranslation();
  useDocumentTitle(t('network.title'));
  const navigate = useNavigate();
  const theme = useTheme();
  const isMobile = useMediaQuery(theme.breakpoints.down('md'));
  // Issue #1791: the page opens on the ego-network of the self contact
  // (`?full=false`); the whole account is an explicit opt-in (it is slow to
  // load and, above the render ceiling, shows the list-view fallback instead
  // of the canvas).
  const [fullNetwork, setFullNetwork] = useState(false);
  // ADR 0043 decision 2: the organisations, places and pets the contacts link to
  // are an explicit opt-in (the server only returns them when asked).
  const [showEntities, setShowEntities] = useState(false);
  const { data, loading, error, refetch } = useGraph(fullNetwork, showEntities);
  const { circles: circleEntities, circleNamesByUid, loading: circlesLoading } = useCircles();

  const [filters, setFilters] = useState(() => loadNetworkFilters());
  const { selectedCircle, showRelationships, showActivities, showCircles, centeredNodeId } =
    filters;
  const setSelectedCircle = (value: string) => setFilters((f) => ({ ...f, selectedCircle: value }));
  const setShowRelationships = (value: boolean) =>
    setFilters((f) => ({ ...f, showRelationships: value }));
  const setShowActivities = (value: boolean) =>
    setFilters((f) => ({ ...f, showActivities: value }));
  const setShowCircles = (value: boolean) => setFilters((f) => ({ ...f, showCircles: value }));
  const setCenteredNodeId = (value: string | null) =>
    setFilters((f) => ({ ...f, centeredNodeId: value }));
  const [editingActivity, setEditingActivity] = useState<Activity | null>(null);
  // ADR 0008: a 412 means the activity changed elsewhere since the edit began;
  // "Load latest" closes the edit so reopening fetches the current version.
  const { handleConflict, conflictDialog } = useRecordConflict(() => handleActivityEditClose());
  const [editValues, setEditValues] = useState<{
    activityTitle?: string;
    activityDescription?: string;
    activityLocation?: string;
    activityDate?: string;
    activityEndDate?: string;
    activityContacts?: Contact[];
  }>({});
  const [endDateError, setEndDateError] = useState('');
  const [allContacts, setAllContacts] = useState<Contact[]>([]);

  // Persist the consolidated filter state to localStorage
  useEffect(() => {
    saveNetworkFilters(filters);
  }, [filters]);

  useEffect(() => {
    if (!data || !centeredNodeId) return;
    const nodeExists = data.nodes.some((n) => n.id === centeredNodeId);
    if (!nodeExists) {
      setCenteredNodeId(null);
    }
  }, [data, centeredNodeId]);

  // Extract unique circle names from the Circle entity list
  const circleNames = useMemo(() => {
    return circleEntities.map((c) => c.name).sort();
  }, [circleEntities]);

  // What the circle Select may show. While the list loads, the persisted
  // circle is offered as its own option so the control is not blank (and MUI
  // does not warn about an out-of-range value); once loaded, a stale value
  // renders as "all circles" for the one render before the effect below
  // clears it.
  const circleOptions = useMemo(
    () =>
      circlesLoading && selectedCircle && !circleNames.includes(selectedCircle)
        ? [...circleNames, selectedCircle]
        : circleNames,
    [circlesLoading, selectedCircle, circleNames],
  );
  const circleSelectValue = circleOptions.includes(selectedCircle) ? selectedCircle : '';

  // Drop a persisted selectedCircle that no longer exists (renamed or
  // deleted since it was saved) once the circle list has actually loaded --
  // otherwise the empty circleNames during the initial fetch would look
  // indistinguishable from "this circle was deleted" and clear it wrongly.
  useEffect(() => {
    if (circlesLoading) return;
    setFilters((f) => dropStaleCircleFilter(f, circleNames));
  }, [circlesLoading, circleNames]);

  // Contact nodes for the center-on-contact autocomplete
  const contactNodes = useMemo(() => {
    if (!data) return [];
    return data.nodes
      .filter((n) => n.type === 'contact')
      .sort((a, b) => a.label.localeCompare(b.label));
  }, [data]);

  // The same filtered node/edge set NetworkGraph draws to canvas -- computed
  // here too (rather than read back from the graph) so the accessible list
  // view (#189) renders from the identical pure function and inputs, and can
  // never disagree with what the canvas shows.
  const filteredGraphData = useMemo(() => {
    if (!data) return { nodes: [], links: [] };
    return computeFilteredGraphData(data, {
      selectedCircle: selectedCircle || undefined,
      showRelationships,
      showActivities,
      showCircles,
      centeredNodeId: centeredNodeId ?? undefined,
      circleNamesByUid,
    });
  }, [
    data,
    selectedCircle,
    showRelationships,
    showActivities,
    showCircles,
    centeredNodeId,
    circleNamesByUid,
  ]);

  // Handle node click - navigate to contact detail
  const handleNodeClick = (node: GraphNode) => {
    if (node.type === 'contact') {
      const contactId = node.id.replace('c-', '');
      void navigate(`/contacts/${contactId}`);
    }
  };

  const handleActivityNodeClick = async (node: GraphNode) => {
    const id = parseInt(node.id.replace('a-', ''), 10);
    try {
      const activity = await getActivity(id);
      setEditingActivity(activity);
      if (allContacts.length === 0) {
        const all = await getAllContacts({ limit: 1000 });
        setAllContacts(all || []);
      }
      setEndDateError('');
      setEditValues({
        activityTitle: activity.title || '',
        activityDescription: activity.description || '',
        activityLocation: activity.location || '',
        // Stored value (saved at 00:00Z), so UTC date is right here; unlike the "today" defaults, see utils/localDate.ts (#1727).
        activityDate: activity.date ? new Date(activity.date).toISOString().split('T')[0] : '',
        activityEndDate: activityDay(activity.end_date),
        activityContacts: activity.contacts || [],
      });
    } catch (err) {
      console.error('Failed to fetch activity:', err);
    }
  };

  const handleActivityEditClose = () => {
    setEditingActivity(null);
    setEditValues({});
  };

  const handleActivitySave = async () => {
    if (!editingActivity || !editValues.activityTitle?.trim()) return;
    try {
      await updateActivity(
        editingActivity.ID,
        {
          title: editValues.activityTitle,
          description: editValues.activityDescription || '',
          location: editValues.activityLocation || '',
          date: editValues.activityDate
            ? new Date(editValues.activityDate).toISOString()
            : new Date().toISOString(),
          end_date: activityEndForUpdate(editValues.activityEndDate),
          contact_ids: editValues.activityContacts?.map((c) => c.ID) || [],
        },
        editingActivity.revision,
      );
      handleActivityEditClose();
      void refetch();
    } catch (err) {
      if (handleConflict(err)) {
        // Issue #4148: a 412 means the activity changed elsewhere, so the
        // graph is already stale even while the conflict dialog is shown.
        void refetch();
        return;
      }
      const fieldError = endDateFieldError(err);
      if (fieldError) {
        setEndDateError(fieldError);
        return;
      }
      console.error('Failed to update activity:', err);
    }
  };

  const handleActivityDelete = async () => {
    if (!editingActivity) return;
    try {
      await deleteActivity(editingActivity.ID, editingActivity.revision);
      handleActivityEditClose();
      void refetch();
    } catch (err) {
      if (handleConflict(err)) {
        // Issue #4148: a 412 means the activity changed elsewhere, so the
        // graph is already stale even while the conflict dialog is shown.
        void refetch();
        return;
      }
      console.error('Failed to delete activity:', err);
    }
  };

  const handleCircleChange = (event: SelectChangeEvent<string>) => {
    setSelectedCircle(event.target.value);
  };

  if (loading && !data) {
    return (
      <Box
        sx={{
          display: 'flex',
          justifyContent: 'center',
          alignItems: 'center',
          minHeight: '60vh',
        }}
      >
        <CircularProgress />
      </Box>
    );
  }

  if (error && !data) {
    return (
      <Box
        sx={{
          p: 2,
        }}
      >
        <Alert severity="error">{error}</Alert>
      </Box>
    );
  }

  if (!data || data.nodes.length === 0) {
    return (
      <Box
        sx={{
          p: 2,
        }}
      >
        <Alert severity="info" role="status">
          {t('network.noData')}
        </Alert>
      </Box>
    );
  }

  return (
    // On phone widths the column of controls is taller than the viewport, so
    // the page itself must be allowed to grow and scroll — pinning it to
    // `100vh - chrome` clips the graph card (T32). On md+ the graph card
    // still targets that height via minHeight (not height), so it keeps
    // filling the viewport as before, but the container is no longer capped
    // there -- the always-in-DOM list view (#189) that follows the graph
    // needs the page free to grow and scroll past that point too.
    <Box
      sx={{
        minHeight: { xs: 'auto', md: 'calc(100vh - 100px)' },
        display: 'flex',
        flexDirection: 'column',
        mt: 2,
        p: 2,
        maxWidth: '100%',
      }}
    >
      <PageHeader
        title={t('network.title')}
        sx={{ mb: 2 }}
        actions={<PeopleViewSwitcher current="network" />}
      />
      {loading && <LinearProgress sx={{ mb: 1 }} />}
      {error && (
        <Alert severity="error" sx={{ mb: 2 }}>
          {error}
        </Alert>
      )}
      {data.scoped && !fullNetwork && (
        <Alert severity="info" role="status" sx={{ mb: 2 }}>
          {t('network.egoNotice', { depth: data.depth ?? 2 })}
        </Alert>
      )}
      {/* Controls */}
      <Card
        sx={{
          p: 2,
          mb: 2,
          display: 'flex',
          gap: 2,
          flexWrap: 'wrap',
          alignItems: 'center',
          flexDirection: isMobile ? 'column' : 'row',
          flexShrink: 0,
          overflow: 'visible',
        }}
      >
        <Autocomplete
          size="small"
          sx={{ minWidth: { xs: 0, sm: 200 }, width: isMobile ? '100%' : undefined }}
          options={contactNodes}
          getOptionLabel={(n) => n.label}
          value={contactNodes.find((n) => n.id === centeredNodeId) ?? null}
          onChange={(_e, node) => setCenteredNodeId(node ? node.id : null)}
          renderInput={(params) => <TextField {...params} label={t('network.filterByContact')} />}
          clearOnEscape
        />

        <FormControl
          size="small"
          sx={{ minWidth: { xs: 0, sm: 150 }, width: isMobile ? '100%' : undefined }}
        >
          <InputLabel id="network-circle-filter-label">{t('network.filterByCircle')}</InputLabel>
          <Select
            value={circleSelectValue}
            onChange={handleCircleChange}
            label={t('network.filterByCircle')}
            labelId="network-circle-filter-label"
          >
            <MenuItem value="">{t('network.allCircles')}</MenuItem>
            {circleOptions.map((c) => (
              <MenuItem key={c} value={c}>
                {c}
              </MenuItem>
            ))}
          </Select>
        </FormControl>

        <FormControlLabel
          control={
            <Switch
              checked={fullNetwork}
              onChange={(e) => setFullNetwork(e.target.checked)}
              color="primary"
            />
          }
          label={t('network.showEntireNetwork')}
        />

        <FormControlLabel
          control={
            <Switch
              checked={showRelationships}
              onChange={(e) => setShowRelationships(e.target.checked)}
              color="primary"
            />
          }
          label={t('network.showRelationships')}
        />

        <FormControlLabel
          control={
            <Switch
              checked={showActivities}
              onChange={(e) => setShowActivities(e.target.checked)}
              color="secondary"
            />
          }
          label={t('network.showActivities')}
        />

        <FormControlLabel
          control={
            <Switch
              checked={showCircles}
              onChange={(e) => setShowCircles(e.target.checked)}
              color="warning"
            />
          }
          label={t('network.showCircles')}
        />

        <FormControlLabel
          control={
            <Switch
              checked={showEntities}
              onChange={(e) => setShowEntities(e.target.checked)}
              color="info"
            />
          }
          label={t('network.showEntities')}
        />

        {!isMobile && (
          <Box sx={{ flexBasis: '100%' }}>
            <NetworkLegend
              showCircles={showCircles}
              showActivities={showActivities}
              showRelationships={showRelationships}
              showEntities={showEntities}
            />
          </Box>
        )}
      </Card>

      {isMobile && (
        <Card sx={{ p: 1.5, mb: 2 }}>
          <NetworkLegend
            showCircles={showCircles}
            showActivities={showActivities}
            showRelationships={showRelationships}
            showEntities={showEntities}
          />
        </Card>
      )}

      {/* Graph — the canvas sizes itself to this container, and the graph's
          own pan/zoom controls keep a wide 2D layout usable on phones without
          the page ever scrolling horizontally (T32). */}
      <Card
        sx={{
          flex: { xs: '0 0 auto', md: 1 },
          height: { xs: '65vh', md: 'auto' },
          minHeight: 400,
          position: 'relative',
          overflow: 'hidden',
        }}
      >
        <NetworkGraph
          data={data}
          onNodeClick={handleNodeClick}
          onActivityClick={(p0) => void handleActivityNodeClick(p0)}
          selectedCircle={selectedCircle || undefined}
          showRelationships={showRelationships}
          showActivities={showActivities}
          showCircles={showCircles}
          centeredNodeId={centeredNodeId ?? undefined}
          circleNamesByUid={circleNamesByUid}
        />
      </Card>

      <NetworkListView
        nodes={filteredGraphData.nodes}
        links={filteredGraphData.links}
        onContactClick={handleNodeClick}
      />

      {conflictDialog}
      {editingActivity && (
        <EditTimelineItemDialog
          open
          onClose={handleActivityEditClose}
          onSave={() => void handleActivitySave()}
          onDelete={() => void handleActivityDelete()}
          type="activity"
          values={editValues}
          onChange={(next) => {
            setEditValues(next);
            setEndDateError('');
          }}
          allContacts={allContacts}
          activityEndDateError={endDateError}
        />
      )}
    </Box>
  );
}
