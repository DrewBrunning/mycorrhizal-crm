import { mdiImageMultipleOutline } from '@mdi/js';
import CloudUploadIcon from '@mui/icons-material/CloudUpload';
import LinkIcon from '@mui/icons-material/Link';
import ZoomInIcon from '@mui/icons-material/ZoomIn';
import {
  Alert,
  Box,
  Button,
  CircularProgress,
  DialogActions,
  DialogContent,
  DialogTitle,
  Divider,
  Slider,
  SvgIcon,
  TextField,
  Typography,
} from '@mui/material';
import { useCallback, useEffect, useRef, useState } from 'react';
import Cropper, { type Area } from 'react-easy-crop';
import { useTranslation } from 'react-i18next';
import { API_BASE_URL, apiFetch } from '../api/client';
import type { ImmichPerson } from '../api/immich';
import { getErrorMessage, handleError } from '../utils/errorHandler';
import { UserFacingError } from '../utils/userFacingError';
import AppDialog from './AppDialog';
import ImmichPhotoPickerDialog from './ImmichPhotoPickerDialog';

interface ProfilePictureUploadDialogProps {
  open: boolean;
  onClose: () => void;
  onUpload: (croppedImageBlob: Blob) => Promise<void>;
  // Immich integration (optional — omitted entirely when Immich isn't
  // configured, hiding the "Choose from Immich" entry point).
  immich?: {
    contactUid: string;
    isLinked: boolean;
    onFetchPeople: () => Promise<ImmichPerson[]>;
    onLinkPerson: (person: ImmichPerson) => Promise<void>;
  };
}

// Helper function to create a cropped image blob
async function getCroppedImg(
  imageSrc: string,
  pixelCrop: Area,
  outputSize: number = 400,
): Promise<Blob> {
  const image = await createImage(imageSrc);
  const canvas = document.createElement('canvas');
  const ctx = canvas.getContext('2d');

  if (!ctx) {
    throw new Error('Could not get canvas context');
  }

  // Set canvas size to desired output size
  canvas.width = outputSize;
  canvas.height = outputSize;

  // Draw the cropped image
  ctx.drawImage(
    image,
    pixelCrop.x,
    pixelCrop.y,
    pixelCrop.width,
    pixelCrop.height,
    0,
    0,
    outputSize,
    outputSize,
  );

  // Return as blob
  return new Promise((resolve, reject) => {
    canvas.toBlob(
      (blob) => {
        if (blob) {
          resolve(blob);
        } else {
          reject(new Error('Canvas is empty'));
        }
      },
      'image/jpeg',
      0.9,
    );
  });
}

// Helper function to load an image
function createImage(url: string): Promise<HTMLImageElement> {
  return new Promise((resolve, reject) => {
    const image = new Image();
    image.addEventListener('load', () => resolve(image));
    image.addEventListener('error', (error) => reject(error));
    image.src = url;
  });
}

// True when a paste landed in something the user is typing into; those keep
// the browser's normal paste.
function isEditableTarget(target: EventTarget | null): boolean {
  return (
    target instanceof HTMLElement &&
    (target.isContentEditable || target.closest('input, textarea, select') !== null)
  );
}

// The first image on the clipboard. Files come first; some browsers expose a
// screenshot only as a file-kind item, so those are the fallback.
function firstClipboardImage(data: DataTransfer | null): File | null {
  if (!data) return null;
  for (const file of Array.from(data.files ?? [])) {
    if (file.type.startsWith('image/')) return file;
  }
  for (const item of Array.from(data.items ?? [])) {
    if (item.kind === 'file' && item.type.startsWith('image/')) {
      const file = item.getAsFile();
      if (file) return file;
    }
  }
  return null;
}

export default function ProfilePictureUploadDialog({
  open,
  onClose,
  onUpload,
  immich,
}: ProfilePictureUploadDialogProps) {
  const { t } = useTranslation();
  const [imageSrc, setImageSrc] = useState<string | null>(null);
  const [crop, setCrop] = useState({ x: 0, y: 0 });
  const [zoom, setZoom] = useState(1);
  const [croppedAreaPixels, setCroppedAreaPixels] = useState<Area | null>(null);
  const [uploading, setUploading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [imageUrl, setImageUrl] = useState('');
  const [fetchingUrl, setFetchingUrl] = useState(false);
  const [immichPickerOpen, setImmichPickerOpen] = useState(false);

  const MAX_FILE_SIZE = 10 * 1024 * 1024; // 10MB

  const onCropComplete = useCallback((_croppedArea: Area, croppedAreaPixels: Area) => {
    setCroppedAreaPixels(croppedAreaPixels);
  }, []);

  // The one entry into the decode -> crop -> upload path for a local file:
  // the file input and a clipboard paste (issue #3442) both land here.
  const loadFile = (file: File) => {
    setError(null);

    // Validate file type
    if (!file.type.startsWith('image/')) {
      setError(t('profilePicture.invalidFileType'));
      return;
    }

    // Validate file size
    if (file.size > MAX_FILE_SIZE) {
      setError(t('profilePicture.fileTooLarge'));
      return;
    }

    const reader = new FileReader();
    reader.addEventListener('load', () => {
      setImageSrc(reader.result as string);
      setCrop({ x: 0, y: 0 });
      setZoom(1);
    });
    reader.readAsDataURL(file);
  };

  const handleFileSelect = (event: React.ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0];
    if (!file) return;
    loadFile(file);
  };

  // Issue #3442: paste a screenshot / copied image straight into the dialog.
  // Registered on the document (the dialog has no single focus target) only
  // while the dialog is open and the Immich picker is not on top. Text-only
  // pastes and non-image files are ignored untouched, and a paste inside any
  // editable control (the URL field) keeps its normal behaviour. The latest
  // loadFile is kept in a ref so the listener is not re-bound every render.
  const loadFileRef = useRef(loadFile);
  loadFileRef.current = loadFile;
  useEffect(() => {
    if (!open || immichPickerOpen) return;
    const onPaste = (event: ClipboardEvent) => {
      if (event.defaultPrevented || isEditableTarget(event.target)) return;
      const file = firstClipboardImage(event.clipboardData);
      if (!file) return;
      event.preventDefault();
      loadFileRef.current(file);
    };
    document.addEventListener('paste', onPaste);
    return () => document.removeEventListener('paste', onPaste);
  }, [open, immichPickerOpen]);

  const handleFetchFromUrl = async () => {
    if (!imageUrl.trim()) return;

    setError(null);
    setFetchingUrl(true);

    try {
      const proxyUrl = `${API_BASE_URL}/proxy/image?url=${encodeURIComponent(imageUrl.trim())}`;

      const response = await apiFetch(proxyUrl);

      if (!response.ok) {
        const data = await response.json().catch(() => ({}));
        throw new UserFacingError(data.error || t('profilePicture.urlFetchError'));
      }

      const contentType = response.headers.get('content-type');
      if (!contentType?.startsWith('image/')) {
        throw new UserFacingError(t('profilePicture.invalidFileType'));
      }

      const blob = await response.blob();

      if (blob.size > MAX_FILE_SIZE) {
        throw new UserFacingError(t('profilePicture.fileTooLarge'));
      }

      const reader = new FileReader();
      reader.addEventListener('load', () => {
        setImageSrc(reader.result as string);
        setCrop({ x: 0, y: 0 });
        setZoom(1);
        setImageUrl('');
      });
      reader.readAsDataURL(blob);
    } catch (err) {
      handleError(err, { operation: 'fetching image from URL' });
      setError(getErrorMessage(err));
    } finally {
      setFetchingUrl(false);
    }
  };

  const handleUpload = async () => {
    if (!imageSrc || !croppedAreaPixels) return;

    setUploading(true);
    setError(null);

    try {
      const croppedImage = await getCroppedImg(imageSrc, croppedAreaPixels);
      await onUpload(croppedImage);
      handleClose();
    } catch (err) {
      handleError(err, { operation: 'uploading profile picture' });
      setError(getErrorMessage(err));
    } finally {
      setUploading(false);
    }
  };

  const handleClose = () => {
    setImageSrc(null);
    setCrop({ x: 0, y: 0 });
    setZoom(1);
    setCroppedAreaPixels(null);
    setError(null);
    setImageUrl('');
    setFetchingUrl(false);
    setImmichPickerOpen(false);
    onClose();
  };

  // A photo picked from Immich lands here the same way a fetched URL does —
  // set imageSrc and reset the crop, then the existing crop UI/onUpload
  // handles the rest, untouched.
  const handleImmichImageSelected = (dataUrl: string) => {
    setImmichPickerOpen(false);
    setImageSrc(dataUrl);
    setCrop({ x: 0, y: 0 });
    setZoom(1);
  };

  return (
    <AppDialog open={open} onClose={handleClose} maxWidth="sm" fullWidth>
      <DialogTitle>{t('profilePicture.title')}</DialogTitle>
      <DialogContent>
        {error && (
          <Alert severity="error" sx={{ mb: 2 }}>
            {error}
          </Alert>
        )}

        {!imageSrc ? (
          // File selection view
          <Box>
            <Box
              sx={{
                display: 'flex',
                flexDirection: 'column',
                alignItems: 'center',
                justifyContent: 'center',
                minHeight: 200,
                border: '2px dashed',
                borderColor: 'divider',
                borderRadius: 2,
                p: 4,
                cursor: 'pointer',
                '&:hover': {
                  borderColor: 'primary.main',
                  bgcolor: 'action.hover',
                },
              }}
              component="label"
            >
              <input
                type="file"
                accept="image/*"
                onChange={handleFileSelect}
                style={{ display: 'none' }}
                aria-label={t('profilePicture.selectImage')}
              />
              <CloudUploadIcon sx={{ fontSize: 48, color: 'text.secondary', mb: 1 }} />
              <Typography
                variant="h6"
                sx={{
                  color: 'text.secondary',
                }}
              >
                {t('profilePicture.selectImage')}
              </Typography>
              <Typography
                variant="body2"
                sx={{
                  color: 'text.secondary',
                }}
              >
                {t('profilePicture.dragOrClick')}
              </Typography>
              <Typography
                variant="body2"
                sx={{
                  color: 'text.secondary',
                }}
              >
                {t('profilePicture.pasteHint')}
              </Typography>
            </Box>

            <Divider sx={{ my: 3 }}>
              <Typography
                variant="body2"
                sx={{
                  color: 'text.secondary',
                }}
              >
                {t('profilePicture.or')}
              </Typography>
            </Divider>

            <Box sx={{ display: 'flex', gap: 1, alignItems: 'flex-start' }}>
              <TextField
                fullWidth
                size="small"
                placeholder={t('profilePicture.urlPlaceholder')}
                value={imageUrl}
                onChange={(e) => setImageUrl(e.target.value)}
                disabled={fetchingUrl}
                onKeyDown={(e) => {
                  if (e.key === 'Enter') {
                    e.preventDefault();
                    void handleFetchFromUrl();
                  }
                }}
                slotProps={{
                  input: {
                    startAdornment: <LinkIcon sx={{ mr: 1, color: 'text.secondary' }} />,
                  },
                }}
              />
              <Button
                variant="outlined"
                onClick={() => void handleFetchFromUrl()}
                disabled={!imageUrl.trim() || fetchingUrl}
                sx={{ minWidth: 100 }}
              >
                {fetchingUrl ? <CircularProgress size={20} /> : t('profilePicture.fetch')}
              </Button>
            </Box>

            {immich && (
              <>
                <Divider sx={{ my: 3 }}>
                  <Typography
                    variant="body2"
                    sx={{
                      color: 'text.secondary',
                    }}
                  >
                    {t('profilePicture.or')}
                  </Typography>
                </Divider>
                <Button
                  fullWidth
                  variant="outlined"
                  startIcon={
                    <SvgIcon fontSize="small">
                      <path d={mdiImageMultipleOutline} />
                    </SvgIcon>
                  }
                  onClick={() => setImmichPickerOpen(true)}
                >
                  {t('profilePicture.chooseFromImmich')}
                </Button>
              </>
            )}
          </Box>
        ) : (
          // Cropping view
          <Box>
            <Box
              sx={{
                position: 'relative',
                width: '100%',
                height: 350,
                bgcolor: 'black',
                borderRadius: 1,
                overflow: 'hidden',
              }}
            >
              <Cropper
                image={imageSrc}
                crop={crop}
                zoom={zoom}
                aspect={1}
                onCropChange={setCrop}
                onZoomChange={setZoom}
                onCropComplete={onCropComplete}
                cropShape="round"
                showGrid={false}
              />
            </Box>

            {/* Zoom slider */}
            <Box sx={{ display: 'flex', alignItems: 'center', mt: 2, px: 2 }}>
              <ZoomInIcon sx={{ mr: 2, color: 'text.secondary' }} />
              <Slider
                value={zoom}
                min={1}
                max={3}
                step={0.1}
                onChange={(_, value) => setZoom(value as number)}
                aria-label={t('profilePicture.zoom')}
              />
            </Box>

            {/* Change image button */}
            <Box sx={{ display: 'flex', justifyContent: 'center', mt: 1 }}>
              <Button component="label" size="small" variant="text">
                {t('profilePicture.changeImage')}
                <input
                  type="file"
                  accept="image/*"
                  onChange={handleFileSelect}
                  style={{ display: 'none' }}
                  aria-label={t('profilePicture.changeImage')}
                />
              </Button>
            </Box>
          </Box>
        )}
      </DialogContent>
      <DialogActions>
        <Button onClick={handleClose} disabled={uploading}>
          {t('common.cancel')}
        </Button>
        <Button
          onClick={() => void handleUpload()}
          variant="contained"
          disabled={!imageSrc || uploading}
          startIcon={uploading ? <CircularProgress size={20} /> : undefined}
        >
          {uploading ? t('profilePicture.uploading') : t('common.save')}
        </Button>
      </DialogActions>
      {immich && (
        <ImmichPhotoPickerDialog
          open={immichPickerOpen}
          onClose={() => setImmichPickerOpen(false)}
          contactUid={immich.contactUid}
          isLinked={immich.isLinked}
          onFetchPeople={immich.onFetchPeople}
          onLinkPerson={immich.onLinkPerson}
          onImageSelected={handleImmichImageSelected}
        />
      )}
    </AppDialog>
  );
}
