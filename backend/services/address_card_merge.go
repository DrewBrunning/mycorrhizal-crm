package services

import (
	"slices"
	"strings"

	"mycorrhizal/contactmodel"
	"mycorrhizal/models"

	"github.com/google/uuid"
)

// addressEntry is one address in both of its shapes: the flat columns and the
// Card entry at the same position. Merges move the pair together because
// Contact.BeforeSave keeps a Card entry only when it sits at the same index as
// its flat projection; appending the flat half alone drops every component with
// no flat column (issue #4444).
type addressEntry struct {
	flat models.ContactAddress
	card contactmodel.Address
}

// addressEntries pairs flat with card by position, deep-copying the Card side.
// A flat address whose Card entry is missing or says something else gets the
// entry derived from its flat form, as a plain save would.
func addressEntries(flat []models.ContactAddress, card []contactmodel.Address) []addressEntry {
	out := make([]addressEntry, len(flat))
	for i, f := range flat {
		var c contactmodel.Address
		if i < len(card) && samePostalAndType(models.ContactAddressFromNeutral(card[i]), f) {
			c = cloneCardAddress(card[i])
		} else {
			c = models.AddressFromContactAddress(f)
		}
		// A coordinate or sensitivity may live on the Card alone.
		if f.Coordinates == "" {
			f.Coordinates = c.Coordinates
		}
		if f.Sensitivity == "" {
			f.Sensitivity = c.Sensitivity
		}
		if f.ID == "" {
			f.ID = c.ID
		}
		c.ID, c.Coordinates, c.Sensitivity = f.ID, f.Coordinates, f.Sensitivity
		out[i] = addressEntry{flat: f, card: c}
	}
	return out
}

func splitAddressEntries(entries []addressEntry) ([]models.ContactAddress, []contactmodel.Address) {
	var flat []models.ContactAddress
	var card []contactmodel.Address
	for _, e := range entries {
		flat = append(flat, e.flat)
		card = append(card, e.card)
	}
	return flat, card
}

func samePostalAndType(a, b models.ContactAddress) bool {
	a.ID, a.Coordinates, a.Sensitivity = "", "", ""
	b.ID, b.Coordinates, b.Sensitivity = "", "", ""
	return a == b
}

func cloneCardAddress(a contactmodel.Address) contactmodel.Address {
	a.Components = slices.Clone(a.Components)
	a.Contexts = slices.Clone(a.Contexts)
	if a.Pref != nil {
		pref := *a.Pref
		a.Pref = &pref
	}
	if a.IsOrdered != nil {
		ordered := *a.IsOrdered
		a.IsOrdered = &ordered
	}
	return a
}

// appendAddressEntry appends in, replacing its ID when another entry already
// uses it (JSContact keys addresses by ID).
func appendAddressEntry(entries []addressEntry, in addressEntry) []addressEntry {
	used := func(e addressEntry) bool { return e.flat.ID == in.flat.ID }
	if in.flat.ID != "" && slices.ContainsFunc(entries, used) {
		in.flat.ID = uuid.NewString()
		in.card.ID = in.flat.ID
	}
	return append(entries, in)
}

// absorbDuplicateAddress folds a repeat of kept into it: the stricter
// sensitivity wins, empty coordinates are filled, and kept takes the repeat's
// unprojected components only when it has none of its own.
func absorbDuplicateAddress(kept, dup addressEntry) addressEntry {
	kept.flat = mergeDuplicateAddressMetadata(kept.flat, dup.flat)
	kept.card.Coordinates, kept.card.Sensitivity = kept.flat.Coordinates, kept.flat.Sensitivity
	if len(unprojectedComponents(kept.card)) == 0 {
		kept.card.Components = append(slices.Clone(kept.card.Components), unprojectedComponents(dup.card)...)
	}
	return kept
}

// unprojectedComponents returns the components with no flat ContactAddress
// column.
func unprojectedComponents(a contactmodel.Address) []contactmodel.AddressComponent {
	var out []contactmodel.AddressComponent
	for _, c := range a.Components {
		one := models.ContactAddressFromNeutral(contactmodel.Address{Components: []contactmodel.AddressComponent{c}})
		if one == (models.ContactAddress{}) {
			out = append(out, c)
		}
	}
	return out
}

// unionAddressEntries dedups on the type and every postal field, lowercased and
// trimmed -- a postal address has no single "value" to normalize on; its
// identity is the whole tuple. The T79 sub-street fields (PO box / apartment /
// floor) are part of that tuple. An address with no flat postal field at all is
// told apart by its Card content, so two such entries do not collapse.
//
// Coordinates and Sensitivity are metadata rather than part of the identity:
// see absorbDuplicateAddress (issues #4076, #4444). Entries of a come first and
// win ties.
func unionAddressEntries(a, b []addressEntry) []addressEntry {
	seen := map[string]int{}
	var out []addressEntry
	norm := func(s string) string { return strings.ToLower(strings.TrimSpace(s)) }
	for _, e := range slices.Concat(a, b) {
		f := e.flat
		parts := []string{norm(f.Type), norm(f.Street), norm(f.POBox), norm(f.Apartment), norm(f.Floor), norm(f.City), norm(f.Region), norm(f.Postal), norm(f.Country)}
		if models.FormatAddress(f) == "" {
			parts = append(parts, norm(e.card.Full))
			for _, c := range e.card.Components {
				parts = append(parts, c.Kind, norm(c.Value))
			}
		}
		key := strings.Join(parts, "|")
		if idx, ok := seen[key]; ok {
			out[idx] = absorbDuplicateAddress(out[idx], e)
			continue
		}
		seen[key] = len(out)
		out = appendAddressEntry(out, e)
	}
	return out
}

// mergeImportedAddresses is the import "update" counterpart: every existing
// address survives, a new incoming one is appended with its Card entry, and a
// repeated one (same key as mergeContactValues) is absorbed into each existing
// address it matches.
func mergeImportedAddresses(existing, incoming *models.Contact) {
	if len(incoming.Addresses) == 0 {
		return
	}
	entries := addressEntries(existing.Addresses, existing.Card.Addresses)
	for _, in := range addressEntries(incoming.Addresses, incoming.Card.Addresses) {
		if contactAddressBlank(in.flat) {
			continue
		}
		matched := false
		for i := range entries {
			if contactAddressKey(entries[i].flat) == contactAddressKey(in.flat) {
				entries[i] = absorbDuplicateAddress(entries[i], in)
				matched = true
			}
		}
		if !matched {
			entries = appendAddressEntry(entries, in)
		}
	}
	if len(entries) > 0 {
		existing.Addresses, existing.Card.Addresses = splitAddressEntries(entries)
	}
}
