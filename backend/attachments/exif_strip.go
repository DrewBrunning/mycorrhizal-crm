package attachments

import (
	"bytes"
	"encoding/binary"
	"errors"
)

// ErrMetadataStripFailed means a JPEG carries an APP1 Exif segment that could
// not be removed because the file is malformed. The upload must be rejected:
// returning the original bytes would ship the camera's GPS coordinates and
// serial number into downloads and backups (issue #3458).
var ErrMetadataStripFailed = errors.New("attachments: could not strip EXIF metadata from a malformed JPEG")

// jpegExifSignature is the fixed 6-byte prefix ("Exif\x00\x00") that marks a
// JPEG APP1 segment as carrying EXIF (as opposed to XMP, which also lives in
// APP1 under a different signature).
var jpegExifSignature = []byte("Exif\x00\x00")

// StripImageMetadata removes EXIF/GPS metadata from JPEG and PNG attachments
// at ingest (issue #945): a camera's GPS coordinates and body serial number
// otherwise ride along unchanged into downloads and operator backups. It is
// scoped deliberately narrow:
//
//   - JPEG: only the APP1 segment(s) signed "Exif\x00\x00" are dropped. Other
//     APPn segments (APP0/JFIF, APP2/ICC color profile, APP13/IPTC, a non-Exif
//     APP1 such as XMP) are left alone — stripping the ICC profile would
//     visibly shift color rendering, which is not this issue's concern.
//   - PNG: only the ancillary "eXIf" chunk is dropped; every other chunk
//     (including "iCCP") is kept byte-identical.
//   - Every other content type (including HEIC, and non-image attachments
//     like PDFs) passes through unchanged. HEIC/ISOBMFF metadata stripping
//     needs real box-editing that isn't implemented here — a documented gap,
//     not a silent one (see docs/security/asvs-l2.md P10).
//
// The PNG stripper fails open: a structure it doesn't recognize as
// well-formed PNG returns the original bytes unchanged. The JPEG stripper
// fails closed only where it matters (issue #3458): a malformed JPEG that
// contains an APP1 Exif segment returns ErrMetadataStripFailed, so the caller
// rejects the upload instead of storing GPS data it could not remove. A
// malformed JPEG with no Exif APP1 anywhere has nothing to leak and still
// passes through unchanged.
func StripImageMetadata(data []byte, contentType string) ([]byte, error) {
	switch contentType {
	case "image/jpeg":
		return stripJPEGExif(data)
	case "image/png":
		return stripPNGExif(data), nil
	default:
		return data, nil
	}
}

// containsExifAPP1 reports whether data holds an APP1 marker (FF E1, a 2-byte
// length, then "Exif\x00\x00") anywhere, parsed or not. It is the fail-closed
// test when the segment walk cannot complete.
func containsExifAPP1(data []byte) bool {
	for i := bytes.Index(data, jpegExifSignature); i >= 0; {
		if i >= 4 && data[i-4] == 0xFF && data[i-3] == 0xE1 {
			return true
		}
		next := bytes.Index(data[i+1:], jpegExifSignature)
		if next < 0 {
			return false
		}
		i += 1 + next
	}
	return false
}

// stripJPEGExif walks JPEG segment markers from the SOI and drops any APP1
// segment signed as EXIF. See StripImageMetadata's doc comment for scope.
func stripJPEGExif(data []byte) ([]byte, error) {
	const (
		markerPrefix = 0xFF
		soi          = 0xD8
		eoi          = 0xD9
		sos          = 0xDA
		app1         = 0xE1
	)

	// failed is the one exit for every structure the walk cannot follow: reject
	// when an Exif APP1 is present anywhere (it could not be removed), else
	// pass the original through unchanged — there is no metadata to leak.
	failed := func() ([]byte, error) {
		if containsExifAPP1(data) {
			return nil, ErrMetadataStripFailed
		}
		return data, nil
	}

	if len(data) < 4 || data[0] != markerPrefix || data[1] != soi {
		return failed() // not a JPEG (or too short)
	}

	out := make([]byte, 0, len(data))
	out = append(out, data[0], data[1])
	pos := 2

	for {
		if pos+2 > len(data) {
			return failed() // ran off the end mid-structure
		}
		if data[pos] != markerPrefix {
			return failed() // not a marker where one was expected
		}
		marker := data[pos+1]

		if marker == eoi {
			out = append(out, data[pos], data[pos+1])
			return out, nil
		}
		if marker == sos {
			// Compressed scan data (and any subsequent scans/markers for a
			// progressive JPEG) follows verbatim; nothing past this point is
			// an APPn segment.
			out = append(out, data[pos:]...)
			return out, nil
		}
		if marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7) {
			// TEM / RSTn: standalone, no length field.
			out = append(out, data[pos], data[pos+1])
			pos += 2
			continue
		}

		if pos+4 > len(data) {
			return failed()
		}
		segmentLen := int(binary.BigEndian.Uint16(data[pos+2 : pos+4]))
		if segmentLen < 2 || pos+2+segmentLen > len(data) {
			return failed()
		}
		segment := data[pos : pos+2+segmentLen]

		isExifApp1 := marker == app1 &&
			segmentLen >= 2+len(jpegExifSignature) &&
			bytes.Equal(segment[4:4+len(jpegExifSignature)], jpegExifSignature)

		if !isExifApp1 {
			out = append(out, segment...)
		}
		pos += 2 + segmentLen
	}
}

// stripPNGExif walks PNG chunks after the 8-byte signature and drops any
// "eXIf" chunk. See StripImageMetadata's doc comment for scope.
func stripPNGExif(data []byte) []byte {
	pngSignature := []byte{0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'}
	if len(data) < len(pngSignature) || !bytes.Equal(data[:len(pngSignature)], pngSignature) {
		return data // not a PNG — fail open
	}

	out := make([]byte, 0, len(data))
	out = append(out, data[:len(pngSignature)]...)
	pos := len(pngSignature)

	for {
		if pos == len(data) {
			return out // clean end of input
		}
		// A chunk is: 4-byte length, 4-byte type, length bytes of data, 4-byte CRC.
		if pos+12 > len(data) {
			return data // fail open — truncated chunk header
		}
		chunkLen := int(binary.BigEndian.Uint32(data[pos : pos+4]))
		if chunkLen < 0 || pos+12+chunkLen > len(data) {
			return data // fail open
		}
		chunkType := string(data[pos+4 : pos+8])
		chunkEnd := pos + 12 + chunkLen

		if chunkType != "eXIf" {
			out = append(out, data[pos:chunkEnd]...)
		}
		pos = chunkEnd

		if chunkType == "IEND" {
			// Any trailing bytes past IEND aren't valid PNG structure; keep
			// them verbatim rather than silently drop them.
			if pos < len(data) {
				out = append(out, data[pos:]...)
			}
			return out
		}
	}
}
