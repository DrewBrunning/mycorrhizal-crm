// The gallery's sections: every kind of UI element, static sample data only.
// Each section is a heading with data-testid="gallery-<id>" (ThemeGalleryPage.test.tsx).
import FavoriteIcon from '@mui/icons-material/Favorite';
import PersonIcon from '@mui/icons-material/Person';
import {
  Alert,
  Autocomplete,
  Avatar,
  Badge,
  Box,
  Button,
  Card,
  CardContent,
  Checkbox,
  Chip,
  CircularProgress,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  Divider,
  FormControl,
  FormControlLabel,
  InputLabel,
  LinearProgress,
  Link,
  List,
  ListItem,
  ListItemAvatar,
  ListItemText,
  Menu,
  MenuItem,
  MenuList,
  Paper,
  Popover,
  Radio,
  RadioGroup,
  Select,
  Skeleton,
  Slider,
  SnackbarContent,
  Stack,
  Switch,
  Tab,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableRow,
  Tabs,
  TextField,
  Tooltip,
  Typography,
} from '@mui/material';
import { type ReactNode, useState } from 'react';
import Surface from '../components/Surface';

const COLORS = ['primary', 'secondary', 'success', 'warning', 'error', 'info'] as const;
const VARIANTS = ['contained', 'outlined', 'text'] as const;
// Secondary is a fill/non-text role: only the contained variant is a supported
// use. Outlined/text secondary would put secondary.main on a normal background
// as text, which the standard deliberately does not (and must not) promise.
const TEXT_COLORS = COLORS.filter((color) => color !== 'secondary');

export interface SectionDef {
  id: string;
  title: string;
  render: () => ReactNode;
}

function Typo() {
  return (
    <Stack spacing={1}>
      <Typography variant="h5" component="h3">
        Heading five: page title
      </Typography>
      <Typography variant="h6" component="h3">
        Heading six: section title
      </Typography>
      <Typography variant="subtitle1" component="p">
        Subtitle one for a card heading
      </Typography>
      <Typography variant="body1">
        Body one: the quick brown fox jumps over the lazy dog.
      </Typography>
      <Typography variant="body2">Body two: secondary copy and descriptions.</Typography>
      <Typography variant="caption" sx={{ display: 'block' }}>
        Caption: timestamps and helper text
      </Typography>
      <Typography variant="overline" sx={{ display: 'block' }}>
        Overline label
      </Typography>
      <Typography variant="body1">
        A paragraph with an <Link href="#typography">inline link</Link> in it.
      </Typography>
    </Stack>
  );
}

function Buttons() {
  return (
    <Stack spacing={2}>
      {VARIANTS.map((variant) => (
        <Box key={variant}>
          <Typography variant="subtitle2" component="h3" gutterBottom>
            {variant}
          </Typography>
          <Stack direction="row" spacing={1} useFlexGap sx={{ flexWrap: 'wrap' }}>
            {(variant === 'contained' ? COLORS : TEXT_COLORS).map((color) => (
              <Button key={color} variant={variant} color={color}>
                {color}
              </Button>
            ))}
            <Button variant={variant} className="Mui-focusVisible">
              focus-visible
            </Button>
            <Button variant={variant} disabled>
              disabled
            </Button>
          </Stack>
        </Box>
      ))}
    </Stack>
  );
}

function Forms() {
  const [country, setCountry] = useState('nl');
  return (
    <Stack spacing={2}>
      <Stack direction={{ xs: 'column', md: 'row' }} spacing={2}>
        <TextField label="Name" defaultValue="Ada Lovelace" size="small" fullWidth />
        <TextField label="Focused" defaultValue="Focused field" size="small" focused fullWidth />
        <TextField
          label="With error"
          defaultValue="Not an email"
          size="small"
          error
          helperText="Enter a valid email address"
          fullWidth
        />
        <TextField label="Disabled" defaultValue="Read only" size="small" disabled fullWidth />
      </Stack>
      <TextField
        label="Notes"
        multiline
        minRows={2}
        defaultValue="Met at the conference."
        size="small"
      />
      <Stack direction={{ xs: 'column', md: 'row' }} spacing={2}>
        <FormControl size="small" fullWidth>
          <InputLabel id="gallery-select-label">Country</InputLabel>
          <Select
            labelId="gallery-select-label"
            label="Country"
            value={country}
            onChange={(e) => setCountry(e.target.value)}
          >
            <MenuItem value="nl">Netherlands</MenuItem>
            <MenuItem value="de">Germany</MenuItem>
          </Select>
        </FormControl>
        <Autocomplete
          size="small"
          fullWidth
          options={['Alice Johnson', 'Bob Smith', 'Carol Danvers']}
          defaultValue="Alice Johnson"
          renderInput={(params) => <TextField {...params} label="Contact" />}
        />
        <TextField
          label="Date"
          type="date"
          size="small"
          defaultValue="2026-11-29"
          fullWidth
          slotProps={{ inputLabel: { shrink: true } }}
        />
      </Stack>
      <Stack direction="row" spacing={3} useFlexGap sx={{ flexWrap: 'wrap', alignItems: 'center' }}>
        <FormControlLabel control={<Checkbox defaultChecked />} label="Checked" />
        <FormControlLabel control={<Checkbox />} label="Unchecked" />
        <FormControlLabel control={<Checkbox disabled />} label="Disabled" />
        <RadioGroup row aria-label="Radio sample" defaultValue="a">
          <FormControlLabel value="a" control={<Radio />} label="Option A" />
          <FormControlLabel value="b" control={<Radio />} label="Option B" />
        </RadioGroup>
        <FormControlLabel control={<Switch defaultChecked />} label="Switch on" />
        <FormControlLabel control={<Switch />} label="Switch off" />
        <FormControlLabel control={<Switch disabled defaultChecked />} label="Switch on disabled" />
        <FormControlLabel control={<Switch disabled />} label="Switch off disabled" />
      </Stack>
      <Box sx={{ maxWidth: 320 }}>
        <Typography id="gallery-slider-label" variant="body2">
          Slider
        </Typography>
        <Slider defaultValue={40} aria-labelledby="gallery-slider-label" />
        <Typography id="gallery-slider-disabled-label" variant="body2">
          Slider disabled
        </Typography>
        <Slider disabled defaultValue={40} aria-labelledby="gallery-slider-disabled-label" />
      </Box>
    </Stack>
  );
}

function Feedback() {
  return (
    <Stack spacing={2}>
      <Stack direction="row" spacing={1} useFlexGap sx={{ flexWrap: 'wrap' }}>
        {COLORS.map((color) => (
          <Chip key={color} label={color} color={color} />
        ))}
        {(['success', 'warning', 'error', 'info'] as const).map((color) => (
          <Chip key={`o-${color}`} label={`${color} outlined`} color={color} variant="outlined" />
        ))}
        <Chip label="default" />
      </Stack>
      {(['success', 'info', 'warning', 'error'] as const).map((severity) => (
        <Alert key={severity} severity={severity}>
          {severity} alert: something worth saying.
        </Alert>
      ))}
      <SnackbarContent
        message="Snackbar: contact saved"
        action={
          <Button size="small" color="inherit">
            Undo
          </Button>
        }
      />
    </Stack>
  );
}

function Surfaces() {
  return (
    <Stack spacing={2}>
      <Stack direction={{ xs: 'column', md: 'row' }} spacing={2}>
        <Card sx={{ flex: 1 }}>
          <CardContent>
            <Typography variant="subtitle1" component="p">
              Card
            </Typography>
            <Typography variant="body2">Outlined card on background.paper.</Typography>
          </CardContent>
        </Card>
        <Paper sx={{ flex: 1, p: 2 }}>
          <Typography variant="subtitle1" component="p">
            Paper
          </Typography>
          <Typography variant="body2">Outlined paper.</Typography>
        </Paper>
      </Stack>
      <Stack direction={{ xs: 'column', md: 'row' }} spacing={2}>
        <Surface sx={{ flex: 1 }}>
          <Typography variant="subtitle1" component="p">
            Surface panel
          </Typography>
          <Typography variant="body2">surface.raised with border.subtle.</Typography>
        </Surface>
        <Surface variant="inset" sx={{ flex: 1 }}>
          <Typography variant="subtitle1" component="p">
            Surface inset
          </Typography>
          <Typography variant="body2">surface.sunken well.</Typography>
        </Surface>
      </Stack>
    </Stack>
  );
}

function Data() {
  return (
    <Stack spacing={2}>
      <Table size="small" aria-label="Contacts table">
        <TableHead>
          <TableRow>
            <TableCell>Name</TableCell>
            <TableCell>Email</TableCell>
            <TableCell align="right">Last contact</TableCell>
          </TableRow>
        </TableHead>
        <TableBody>
          {[
            ['Alice Johnson', 'alice@example.com', '3 days ago'],
            ['Bob Smith', 'bob@example.com', '2 weeks ago'],
            ['Carol Danvers', 'carol@example.com', 'Never'],
          ].map(([name, email, last]) => (
            <TableRow key={name} hover>
              <TableCell>{name}</TableCell>
              <TableCell>{email}</TableCell>
              <TableCell align="right">{last}</TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
      <List aria-label="Reminders list" dense>
        <ListItem divider>
          <ListItemText primary="Call Alice" secondary="Tomorrow, 10:00" />
        </ListItem>
        <ListItem>
          <ListItemText primary="Send Bob the notes" secondary="Friday" />
        </ListItem>
      </List>
    </Stack>
  );
}

function Navigation() {
  const [tab, setTab] = useState(0);
  return (
    <Stack spacing={2}>
      <Tabs value={tab} onChange={(_, v: number) => setTab(v)} aria-label="Tabs sample">
        <Tab label="Overview" />
        <Tab label="Notes" />
        <Tab label="Activities" />
      </Tabs>
      <Stack direction={{ xs: 'column', md: 'row' }} spacing={2}>
        <Paper sx={{ flex: 1, p: 1 }}>
          <Typography variant="overline" sx={{ display: 'block', px: 1 }}>
            Sidebar sample
          </Typography>
          <MenuList aria-label="Sidebar sample">
            <MenuItem selected>Dashboard</MenuItem>
            <MenuItem>Contacts</MenuItem>
            <MenuItem>Notes</MenuItem>
          </MenuList>
        </Paper>
        <Box
          sx={(theme) => ({
            flex: 1,
            p: 2,
            borderRadius: 1,
            bgcolor: theme.palette.brandBar.main,
            color: theme.palette.brandBar.contrastText,
          })}
        >
          <Typography variant="subtitle1" component="p">
            Top bar sample
          </Typography>
        </Box>
      </Stack>
    </Stack>
  );
}

function Overlays() {
  const [dialog, setDialog] = useState(false);
  const [menuAnchor, setMenuAnchor] = useState<HTMLElement | null>(null);
  const [popAnchor, setPopAnchor] = useState<HTMLElement | null>(null);
  return (
    <Stack spacing={2}>
      <Stack direction="row" spacing={1} useFlexGap sx={{ flexWrap: 'wrap' }}>
        <Button variant="outlined" onClick={() => setDialog(true)}>
          Open dialog
        </Button>
        <Button variant="outlined" onClick={(e) => setMenuAnchor(e.currentTarget)}>
          Open menu
        </Button>
        <Button variant="outlined" onClick={(e) => setPopAnchor(e.currentTarget)}>
          Open popover
        </Button>
        <Tooltip title="Tooltip text" open describeChild>
          <Button variant="outlined">Tooltip target</Button>
        </Tooltip>
      </Stack>
      <Typography variant="body2" component="p">
        Static previews, for screenshots:
      </Typography>
      <Stack direction={{ xs: 'column', md: 'row' }} spacing={2}>
        <Paper sx={(theme) => ({ flex: 1, bgcolor: theme.palette.surface.raised })}>
          <DialogTitle component="h3">Dialog preview</DialogTitle>
          <DialogContent>Delete this contact? You can undo it from the trash.</DialogContent>
          <DialogActions>
            <Button>Cancel</Button>
            <Button variant="contained" color="error">
              Delete
            </Button>
          </DialogActions>
        </Paper>
        <Paper sx={(theme) => ({ flex: 1, bgcolor: theme.palette.surface.raised })}>
          <MenuList aria-label="Menu preview">
            <MenuItem>Edit</MenuItem>
            <MenuItem>Archive</MenuItem>
            <Divider />
            <MenuItem>Delete</MenuItem>
          </MenuList>
        </Paper>
      </Stack>
      <Dialog open={dialog} onClose={() => setDialog(false)} aria-labelledby="gallery-dialog-title">
        <DialogTitle id="gallery-dialog-title">Dialog</DialogTitle>
        <DialogContent>Dialog content on surface.raised.</DialogContent>
        <DialogActions>
          <Button onClick={() => setDialog(false)}>Close</Button>
        </DialogActions>
      </Dialog>
      <Menu anchorEl={menuAnchor} open={Boolean(menuAnchor)} onClose={() => setMenuAnchor(null)}>
        <MenuItem onClick={() => setMenuAnchor(null)}>Menu item one</MenuItem>
        <MenuItem onClick={() => setMenuAnchor(null)}>Menu item two</MenuItem>
      </Menu>
      <Popover
        anchorEl={popAnchor}
        open={Boolean(popAnchor)}
        onClose={() => setPopAnchor(null)}
        anchorOrigin={{ vertical: 'bottom', horizontal: 'left' }}
      >
        <Typography sx={{ p: 2 }}>Popover content</Typography>
      </Popover>
    </Stack>
  );
}

function Indicators() {
  return (
    <Stack direction="row" spacing={3} useFlexGap sx={{ flexWrap: 'wrap', alignItems: 'center' }}>
      <Avatar sx={{ bgcolor: 'secondary.main', color: 'secondary.contrastText' }}>AJ</Avatar>
      <Avatar sx={{ bgcolor: 'primary.main', color: 'primary.contrastText' }}>
        <PersonIcon />
      </Avatar>
      <Badge badgeContent={4} color="primary">
        <FavoriteIcon aria-label="Favourites" />
      </Badge>
      <Badge badgeContent={12} color="error">
        <PersonIcon aria-label="People" />
      </Badge>
      <Box sx={{ width: 160 }}>
        <LinearProgress aria-label="Linear progress" variant="determinate" value={60} />
      </Box>
      <CircularProgress aria-label="Circular progress" size={28} />
      <Skeleton variant="rounded" width={120} height={24} />
    </Stack>
  );
}

function States() {
  return (
    <Stack direction={{ xs: 'column', md: 'row' }} spacing={2}>
      <Surface variant="inset" sx={{ flex: 1, textAlign: 'center' }}>
        <Typography variant="subtitle1" component="p">
          No contacts yet
        </Typography>
        <Typography variant="body2" sx={{ mb: 1 }}>
          Add your first contact to get started.
        </Typography>
        <Button variant="contained">Add contact</Button>
      </Surface>
      <Alert
        severity="error"
        sx={{ flex: 1 }}
        action={
          <Button color="inherit" size="small">
            Try again
          </Button>
        }
      >
        Contacts are unavailable.
      </Alert>
    </Stack>
  );
}

function Samples() {
  return (
    <Stack spacing={2}>
      <Paper sx={{ p: 1.5 }}>
        <Typography variant="caption" sx={{ display: 'block', color: 'text.secondary' }}>
          29 Nov 2026
        </Typography>
        <Typography variant="subtitle1" component="p">
          Coffee with Alice
        </Typography>
        <Typography variant="body2">Talked about the new project and the offsite.</Typography>
      </Paper>
      <Card>
        <CardContent sx={{ display: 'flex', alignItems: 'center', gap: 2 }}>
          <ListItemAvatar sx={{ minWidth: 0 }}>
            <Avatar sx={{ bgcolor: 'primary.main', color: 'primary.contrastText' }}>AJ</Avatar>
          </ListItemAvatar>
          <Box sx={{ flexGrow: 1 }}>
            <Typography variant="subtitle1" component="p">
              Alice Johnson
            </Typography>
            <Typography variant="body2">alice@example.com · +1 555-0101</Typography>
          </Box>
          <Chip label="Overdue" color="warning" size="small" />
        </CardContent>
      </Card>
    </Stack>
  );
}

export const SECTIONS: SectionDef[] = [
  { id: 'typography', title: 'Typography and links', render: Typo },
  { id: 'buttons', title: 'Buttons', render: Buttons },
  { id: 'forms', title: 'Form controls', render: Forms },
  { id: 'feedback', title: 'Chips, alerts and snackbar', render: Feedback },
  { id: 'surfaces', title: 'Cards and surfaces', render: Surfaces },
  { id: 'data', title: 'Tables and lists', render: Data },
  { id: 'navigation', title: 'Tabs and navigation', render: Navigation },
  { id: 'overlays', title: 'Dialog, menu, popover and tooltip', render: Overlays },
  { id: 'indicators', title: 'Avatars, badges and progress', render: Indicators },
  { id: 'states', title: 'Empty and error states', render: States },
  { id: 'samples', title: 'Timeline row and contact card', render: Samples },
];
