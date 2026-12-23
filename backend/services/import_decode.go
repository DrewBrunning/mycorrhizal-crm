package services

import (
	"unicode/utf8"

	"mycorrhizal/contactmodel"

	"golang.org/x/text/encoding/charmap"
	"golang.org/x/text/encoding/unicode"
)

// ImportEncodingFallbackMessage is the file-level warning shown when an
// uploaded CSV/VCF was not valid UTF-8 and was read as Windows-1252 instead
// (issue #2669). Clients match on the diagnostic's concept ("encoding"); the
// message is the English fallback.
const ImportEncodingFallbackMessage = "file was not UTF-8; read as Windows-1252"

// ImportEncodingConcept is the Diagnostic.Concept of the encoding warning.
const ImportEncodingConcept = "encoding"

// DecodeImportText is the single decoding layer for uploaded text files (CSV,
// VCF) before any parser sees them. It does two things:
//
//  0. Decodes UTF-16 (issue #3452): a leading FF FE (little-endian) or FE FF
//     (big-endian) byte-order mark is what Outlook and Excel's "Unicode Text"
//     write. The file is decoded to UTF-8 and the BOM dropped, with no
//     fallback diagnostic. Only a BOM selects UTF-16; BOM-less UTF-16 is not
//     guessed at.
//  1. Strips one leading UTF-8 BOM (issues #2662): Excel's "CSV UTF-8" and
//     many Windows exporters write one, and left in place it becomes part of
//     the first header ("\ufeffFirst Name"), which then maps to nothing.
//  2. If the bytes are not valid UTF-8, reads the WHOLE file as Windows-1252
//     (issue #2669) and returns a warn Diagnostic, so Latin-1/Windows-1252
//     exports from older Windows tools import as "José" instead of storing
//     U+FFFD. Windows-1252 is a superset of printable Latin-1, and every byte
//     maps to some code point, so the output is always valid UTF-8. A file
//     that is a mix of UTF-8 and stray single bytes is read as Windows-1252 as
//     a whole: one deterministic encoding, never per-byte guessing.
//
// Valid UTF-8 input is returned untouched and with no diagnostic.
func DecodeImportText(data []byte) ([]byte, []contactmodel.Diagnostic) {
	if decoded, ok := decodeUTF16WithBOM(data); ok {
		return decoded, nil
	}
	data = stripUTF8BOM(data)
	if utf8.Valid(data) {
		return data, nil
	}
	// charmap decoding cannot fail: every byte value has a mapping.
	decoded, _ := charmap.Windows1252.NewDecoder().Bytes(data)
	return decoded, []contactmodel.Diagnostic{{
		Severity: "warn",
		Concept:  ImportEncodingConcept,
		Message:  ImportEncodingFallbackMessage,
	}}
}

// decodeUTF16WithBOM decodes data to UTF-8 when it starts with a UTF-16 byte
// order mark (FF FE little-endian, FE FF big-endian), dropping the BOM. ok is
// false for anything else. The BOM is matched here and skipped, so the decoder
// never has to guess; malformed units (an odd trailing byte, an unpaired
// surrogate) decode to U+FFFD, so the output is always valid UTF-8.
func decodeUTF16WithBOM(data []byte) (decoded []byte, ok bool) {
	if len(data) < 2 {
		return nil, false
	}
	var order unicode.Endianness
	switch {
	case data[0] == 0xFF && data[1] == 0xFE:
		order = unicode.LittleEndian
	case data[0] == 0xFE && data[1] == 0xFF:
		order = unicode.BigEndian
	default:
		return nil, false
	}
	decoded, _ = unicode.UTF16(order, unicode.IgnoreBOM).NewDecoder().Bytes(data[2:])
	return decoded, true
}
