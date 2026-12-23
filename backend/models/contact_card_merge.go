package models

import (
	"reflect"
	"strings"

	"mycorrhizal/contactmodel"
	"mycorrhizal/photostore"
)

// mergeRecordFromFlat reconciles the neutral Record derived fresh from a
// Contact's current flat legacy fields (fresh) with the authoritative
// full-fidelity Record already persisted on that Contact (loaded), and
// returns the Record BeforeSave should write back.
//
// T75:
// BeforeSave used to overwrite the loaded Card/CRM/Passthrough wholesale with
// the fresh flat-field derivation, which silently destroyed every member that
// has no flat-field home — pronouns (SpeakToAs), hobbies/expertise
// (PersonalInfo), address components outside the flat projection (the nine
// kinds with no editor demand: room, building, block, district,
// subdistrict, direction, landmark, number, separator — the PO box /
// apartment / floor kinds gained a flat home in T79), rich per-entry metadata
// (pref, features, extra contexts, entry ids), CRMEnvelope.Kind (T27's
// pet/animal marker), and the whole Passthrough column. The merge rule,
// chosen and documented 2026-08-12 (T75 item 2):
//
//   - The flat fields are the source of truth for everything they can
//     express; the loaded Card is the source of truth for everything they
//     cannot.
//
//   - Array-backed flat collections (Emails, Phones, IMPPs, URLs, Addresses)
//     are merged per-entry (see mergeProjectedArray): an entry whose flat
//     projection still matches the loaded card's entry was never touched by
//     the caller, so the loaded entry survives whole — unprojected data
//     included. An entry whose projection differs (or that sits beyond the
//     loaded array's length) was deliberately expressed through the lossy
//     flat shape, so the fresh derivation wins; losing that entry's
//     unprojected data there is correct, because the caller said so.
//
//     This is a strict superset of the ticket's original whole-array
//     dirty-comparison rule (compare the whole flat array; rebuild
//     everything from flat when any entry differs). The per-entry rule
//     preserves at least as much in every case and additionally preserves
//     untouched entries' unprojected components when the caller appends a new
//     one — which matters because MergeImportedContact (T49) appends to the
//     flat arrays, so the whole-array rule would have destroyed the existing
//     entries' apartment/PO-box data the first time an import added a
//     different address. The ticket rejected "positional pairing" on the
//     (incorrect) grounds that no plain-save path writes the flat arrays;
//     the actual writers do, so per-index dirty comparison is required to
//     keep their non-flat data intact.
//
//   - Scalar-backed collections (Name, Nicknames, Organizations, Titles,
//     Anniversaries) use the same idea against their flat scalar(s): keep
//     the loaded collection whole when the flat scalars still project from
//     it, take the fresh derivation otherwise.
//
//   - Card members with no flat representation at all (SpeakToAs,
//     PersonalInfo, Notes, Keywords, SocialProfiles, OtherOnlineServices,
//     Members, RelatedTo, Localizations, ContactURIs, Calendars,
//     FreeBusyURLs, SchedulingAddresses, CryptoKeys, Directories,
//     PreferredLanguages, Card.Kind, ...) are preserved unconditionally:
//     nothing can edit them via the flat shape, so there is nothing to
//     compare and no ambiguity.
//
//   - Media is split by kind: photo is flat-owned (Contact.Photo /
//     PhotoThumbnail) and normally comes from fresh; logo/sound have no flat
//     home and are preserved from loaded. The one exception (see mergeMedia):
//     a loaded photo entry whose URI is a remote http(s) URL not yet
//     downloaded to the photo store is preserved even when fresh has no photo
//     entry — it is a transient reference the ingesting caller resolves to
//     flat state later, and must not be lost by a plain db.Save in the
//     meantime (ADR 0012 INV-D8).
//
//   - CRMEnvelope.Kind is preserved unconditionally (no flat field, T27);
//     the flat-owned envelope fields (Circles, HowWeMet, WorkInformation,
//     ContactInformation, Gender) always come from fresh — Gender since
//     issue #515 gave it a flat scalar (Contact.Gender) and an envelope home.
//
//   - Passthrough is preserved when fresh has none (VCardExtra empty — the
//     common ApplyRecordToContact-created case, whose imported unknown
//     vCard/JSContact properties live only on the loaded column), and taken
//     from fresh otherwise (a caller that set VCardExtra deliberately).
func mergeRecordFromFlat(loaded, fresh contactmodel.Record) contactmodel.Record {
	mergedCard := mergeCardWithFlat(loaded.Card, fresh.Card)
	merged := contactmodel.Record{
		UID:  fresh.UID,
		ETag: fresh.ETag,
		Card: mergedCard,
		Envelope: contactmodel.CRMEnvelope{
			// Kind has no flat-field home — it lives only in the crm JSON
			// column, set via ApplyRecordToContact (T27). Preserve it.
			Kind: loaded.Envelope.Kind,
			// The flat-owned envelope fields always come from fresh:
			// Circles/HowWeMet/WorkInformation/ContactInformation have flat
			// scalars/columns, and Gender joined them in issue #515
			// (Contact.Gender is its flat scalar). Flat fields are
			// authoritative for what they can express.
			Circles:            fresh.Envelope.Circles,
			HowWeMet:           fresh.Envelope.HowWeMet,
			WorkInformation:    fresh.Envelope.WorkInformation,
			ContactInformation: fresh.Envelope.ContactInformation,
			Gender:             fresh.Envelope.Gender,
			// Ambient mirrors the flat Contact.Ambient column (issue #1733).
			Ambient: fresh.Envelope.Ambient,
			// TargetCloseness mirrors the flat Contact.TargetCloseness (issue #1796).
			TargetCloseness: fresh.Envelope.TargetCloseness,
			// Periods have no flat-field home (no RFC home either — ADR
			// 0023), so the flat path cannot express them and fresh never has
			// any. Preserve the loaded periods whose Card entry still exists
			// in the merged Card; an entry the flat caller deleted takes its
			// period with it rather than leaving a dangling reference. This is
			// the same "loaded is authoritative for what flat cannot express"
			// rule the rest of the merge follows.
			Periods: loaded.Envelope.PruneOrphanPeriods(mergedCard),
			// PersonalInfoMeta (issue #1738) has no flat-field home either.
			// PersonalInfo entries themselves are preserved from loaded
			// unconditionally (see mergeCardWithFlat), so their metadata must
			// survive a plain save too; deriveDenormalized prunes keys whose
			// entry no longer exists.
			PersonalInfoMeta: loaded.Envelope.PersonalInfoMeta,
		},
	}
	if reflect.DeepEqual(fresh.Passthrough, contactmodel.Passthrough{}) {
		// No flat source (VCardExtra empty) — the loaded Passthrough holds
		// imported unknown-property data with no flat home; preserve it.
		merged.Passthrough = loaded.Passthrough
	} else {
		merged.Passthrough = fresh.Passthrough
	}
	return merged
}

// mergeCardWithFlat applies the T75 rules to the Card half of the record:
// flat-owned sub-structures come from fresh (subject to the per-entry /
// scalar dirty comparison below), everything else survives from loaded.
func mergeCardWithFlat(loaded, fresh contactmodel.Card) contactmodel.Card {
	merged := loaded
	// Card.UID mirrors the flat VCardUID column (docs/adrs/0002-correspondence-table-locked-oracle.md "uid"
	// row, populated by RecordFromContact), so it is flat-owned — always from
	// fresh, never carried over from a stale loaded value.
	merged.UID = fresh.UID
	merged.Name = mergeName(loaded.Name, fresh.Name)
	merged.Nicknames = mergeNicknames(loaded.Nicknames, fresh.Nicknames)
	merged.Organizations = mergeOrganizations(loaded.Organizations, fresh.Organizations)
	merged.Titles = mergeTitles(loaded.Titles, fresh.Titles)
	merged.Emails = mergeProjectedArray(loaded.Emails, fresh.Emails, projectEmail)
	merged.Phones = mergeProjectedArray(loaded.Phones, fresh.Phones, projectPhone)
	merged.ImppAddresses = mergeProjectedArray(loaded.ImppAddresses, fresh.ImppAddresses, projectImpp)
	merged.Addresses = mergeAddresses(loaded.Addresses, fresh.Addresses)
	merged.Anniversaries = mergeAnniversaries(loaded.Anniversaries, fresh.Anniversaries)
	merged.Links = mergeProjectedArray(loaded.Links, fresh.Links, projectLink)
	merged.Media = mergeMedia(loaded.Media, fresh.Media)
	// Every other Card member (SpeakToAs, PersonalInfo, Notes, Keywords,
	// SocialProfiles, OtherOnlineServices, Members, RelatedTo,
	// Localizations, ContactURIs, Calendars, FreeBusyURLs,
	// SchedulingAddresses, CryptoKeys, Directories, PreferredLanguages,
	// Kind/Language/ProdID/Created/Updated) has no flat home and is
	// carried over from `loaded` untouched by virtue of the copy above.
	return merged
}

// mergeProjectedArray merges a freshly-derived card collection onto the
// loaded one. proj maps a card entry to its flat projection (the flat struct
// the same data round-trips through). For each position, if the loaded
// entry's projection still matches the fresh entry's, the caller never
// touched that entry's flat form and the loaded entry survives whole; else
// (or past the loaded array's length) the fresh entry wins. Trailing loaded
// entries past the fresh array's length are dropped — the caller deleted
// them.
func mergeProjectedArray[T, F any](loaded, fresh []T, proj func(T) F) []T {
	result := make([]T, len(fresh))
	for i := range fresh {
		if i < len(loaded) && reflect.DeepEqual(proj(loaded[i]), proj(fresh[i])) {
			result[i] = loaded[i]
		} else {
			result[i] = fresh[i]
		}
	}
	return result
}

// mergeAddresses is mergeProjectedArray for addresses, with one difference:
// an entry ID on only ONE side does not make the projections differ. The
// flat shape gained an ID only for the contact map (ADR 0031), so a fresh
// derivation from a flat entry that has none (a writer that predates it) must
// not read as "the caller edited this address" and discard the loaded entry's
// ID, its address Period (CRMEnvelope.Periods keys on it) and its unprojected
// components. When both sides carry an ID they must agree, like any other
// projected field.
//
// The other two contact-map fields (ADR 0031) get the same one-sided
// tolerance, but only in the loaded->fresh direction. Coordinates and
// Sensitivity were added to both shapes at once, but migration 000071
// backfilled only `id`: a contact imported with a vCard/JSContact GEO before
// v1.4.0 carries its coordinate on the loaded Card entry alone, so the fresh
// flat derivation cannot reproduce it. That absence is the lossy flat shape's
// limit, not an edit — without the tolerance the fresh (lossy) entry would
// replace the loaded one and drop the coordinate AND every unprojected
// component (#1440). A value present on the fresh side is a real edit
// expressed through flat (or a clear) and still wins. deriveDenormalized
// mirrors the surviving coordinate back onto the flat column afterwards, so
// the map endpoint — which reads flat — sees it too.
func mergeAddresses(loaded, fresh []contactmodel.Address) []contactmodel.Address {
	result := make([]contactmodel.Address, len(fresh))
	for i := range fresh {
		result[i] = fresh[i]
		if i >= len(loaded) {
			continue
		}
		l, f := projectAddress(loaded[i]), projectAddress(fresh[i])
		if l.ID == "" || f.ID == "" {
			l.ID, f.ID = "", ""
		}
		if l.Coordinates != "" && f.Coordinates == "" {
			l.Coordinates = ""
		}
		if l.Sensitivity != "" && f.Sensitivity == "" {
			l.Sensitivity = ""
		}
		if reflect.DeepEqual(l, f) {
			result[i] = loaded[i]
		}
	}
	return result
}

// PreserveSensitiveAddresses returns the addresses a CardDAV/WebDAV client
// just PUT (incoming) with every above-normal address the server already held
// (existing) re-attached. It is the write half of the CardDAV
// address-sensitivity gate: the read half (RecordForContactForSync) withholds
// a private/secret address, so the client could not have seen it, and a WebDAV
// PUT replaces the whole resource — without this, a routine client edit would
// silently delete the address (and its geo: coordinate).
//
// Matching, in order:
//  1. Stable ID (vCard 4 PROP-ID, minted by ADR 0031 and round-tripped by the
//     exporters).
//  2. A normalized rendering of the address line, because vCard 3.0 has no
//     PROP-ID and a client there echoes the ADR back without one.
//
// On a match the existing (server) entry wins verbatim: the client cannot see
// the address, so its copy is stale by definition and the server state —
// including Sensitivity, Coordinates and any unprojected components — is
// authoritative. An existing entry with no match is appended. Entries at
// normal/empty sensitivity are ignored: the client may add, edit and delete
// those freely. Neither input slice is mutated; incoming is returned unchanged
// when there is nothing to preserve.
//
// existing is the persisted neutral Card slice (Contact.Card.Addresses), not
// the flat fields: a LABEL-only address has no flat representation, so
// reconstructing it from flat would drop its Full line. The caller must pass
// the Card copy (models trap #3: prefer the persisted record over the flat
// derivation).
//
// Matching policy (deliberately NOT shared with the MCP helper):
//   - ID match: the SERVER copy wins verbatim. A DAV client can never have
//     seen a private/secret address, so any ID it echoes is stale.
//   - ID-less: normalized address line only (matchAddressIndex). The
//     component list is not consulted.
//
// services.PreserveHiddenSensitiveElements (MCP update_contact, ADR 0047
// section 4) differs on both counts: there the CALLER's copy wins on an ID
// match (the assistant may have read with include_sensitive, so a supplied
// element is a deliberate edit) and the ID-less fallback is the full component
// list. Merging them would change one surface's behaviour, so they stay
// separate; controllers/sensitive_preservation_equivalence_test.go pins the
// outcomes the two surfaces must share. The personalInfo half of this PUT is
// MergePersonalInfoFromRemote; CarryForwardAddressSensitivity is the
// subscription-sync counterpart.
func PreserveSensitiveAddresses(existing []contactmodel.Address, incoming []contactmodel.Address) []contactmodel.Address {
	hasSensitive := false
	for i := range existing {
		if isSensitiveAddressSensitivity(existing[i].Sensitivity) {
			hasSensitive = true
			break
		}
	}
	if !hasSensitive {
		return incoming
	}

	out := append([]contactmodel.Address(nil), incoming...)
	for i := range existing {
		e := existing[i]
		if !isSensitiveAddressSensitivity(e.Sensitivity) {
			continue
		}
		if idx := matchAddressIndex(out, e); idx >= 0 {
			out[idx] = e
		} else {
			out = append(out, e)
		}
	}
	return out
}

// CarryForwardAddressSensitivity returns incoming with the Sensitivity of any
// matching local (existing) above-normal address applied. It is the inbound
// counterpart to PreserveSensitiveAddresses, for the contact-subscription
// reconcile: the remote CardDAV server is the source of truth for address
// *content*, so an address it deleted is not resurrected — but `Sensitivity`
// is a local-only classification with no RFC home, so a remote update must not
// silently downgrade a locally-marked private/secret address to normal (which
// would re-enable an export/sync leak on the next read). Matching by ID, then
// normalized line, exactly as PreserveSensitiveAddresses. If the remote
// changed the content enough not to match, the classification is treated as
// no longer attached. existing is the persisted neutral Card slice
// (Contact.Card.Addresses), as in PreserveSensitiveAddresses. Neither input
// slice is mutated.
func CarryForwardAddressSensitivity(existing []contactmodel.Address, incoming []contactmodel.Address) []contactmodel.Address {
	changed := false
	var out []contactmodel.Address
	for i := range existing {
		e := existing[i]
		if !isSensitiveAddressSensitivity(e.Sensitivity) {
			continue
		}
		if out == nil {
			out = append([]contactmodel.Address(nil), incoming...)
		}
		if idx := matchAddressIndex(out, e); idx >= 0 && out[idx].Sensitivity != e.Sensitivity {
			out[idx].Sensitivity = e.Sensitivity
			changed = true
		}
	}
	if !changed {
		return incoming
	}
	return out
}

// isSensitiveAddressSensitivity reports whether an address classification is
// above the always-shareable "normal" (an empty value means normal, per the
// flat/neutral model that treats "" and "normal" identically).
func isSensitiveAddressSensitivity(sensitivity string) bool {
	return IsSensitiveSensitivity(sensitivity)
}

// matchAddressIndex returns the index in addresses that corresponds to the
// existing neutral entry: by stable ID when both sides carry one, else by the
// normalized display line. -1 when there is no match.
func matchAddressIndex(addresses []contactmodel.Address, existing contactmodel.Address) int {
	if existing.ID != "" {
		for i := range addresses {
			if addresses[i].ID == existing.ID {
				return i
			}
		}
	}
	key := normalizedAddressLine(contactAddressFromNeutral(existing))
	if key == "" {
		return -1
	}
	for i := range addresses {
		if normalizedAddressLine(contactAddressFromNeutral(addresses[i])) == key {
			return i
		}
	}
	return -1
}

// normalizedAddressLine renders a flat address to a case- and
// whitespace-insensitive line, so the same address echoed back by a DAV client
// (which may differ only in casing or spacing) matches. FormatAddress already
// carries the T79 sub-street parts, so an address edited to a different
// apartment does not match — which is correct: that is a different address.
func normalizedAddressLine(a ContactAddress) string {
	return strings.Join(strings.Fields(strings.ToLower(FormatAddress(a))), " ")
}

// mergeName keeps the loaded Name whole when the flat name scalars still
// project from it (its components produce the same five scalar fields), and
// takes the fresh derivation otherwise — so sortAs/isOrdered/full/phonetic
// survive a plain save but a real name edit replaces the whole Name.
func mergeName(loaded, fresh *contactmodel.Name) *contactmodel.Name {
	if namesProjectionEqual(loaded, fresh) {
		return loaded
	}
	return fresh
}

func namesProjectionEqual(loaded, fresh *contactmodel.Name) bool {
	proj := func(n *contactmodel.Name) map[string]string {
		out := map[string]string{"title": "", "given": "", "given2": "", "surname": "", "credential": ""}
		if n == nil {
			return out
		}
		for _, comp := range n.Components {
			switch comp.Kind {
			case "title":
				out["title"] = comp.Value
			case "given":
				out["given"] = comp.Value
			case "given2":
				out["given2"] = comp.Value
			case "surname":
				out["surname"] = comp.Value
			case "credential":
				out["credential"] = comp.Value
			}
		}
		return out
	}
	return reflect.DeepEqual(proj(loaded), proj(fresh))
}

// mergeNicknames keeps the loaded set whole when the flat Nickname scalar
// still matches its first entry's name (extra nicknames have no flat home),
// and takes the fresh derivation otherwise (a changed scalar, or an empty
// scalar meaning "clear them").
func mergeNicknames(loaded, fresh []contactmodel.Nickname) []contactmodel.Nickname {
	if len(loaded) > 0 && len(fresh) > 0 && loaded[0].Name == fresh[0].Name {
		return loaded
	}
	if len(loaded) == 0 && len(fresh) == 0 {
		return loaded
	}
	return fresh
}

// mergeOrganizations keeps the loaded set whole when the flat
// Organization/Department scalars still project from it (Organization[0] and
// its first unit), and takes the fresh derivation otherwise — so
// sortAs/extra-units survive a plain save but a real org edit replaces it.
func mergeOrganizations(loaded, fresh []contactmodel.Organization) []contactmodel.Organization {
	if orgProjectionEqual(loaded, fresh) {
		return loaded
	}
	return fresh
}

func orgProjectionEqual(loaded, fresh []contactmodel.Organization) bool {
	proj := func(orgs []contactmodel.Organization) [2]string {
		if len(orgs) == 0 {
			return [2]string{"", ""}
		}
		unit := ""
		if len(orgs[0].Units) > 0 {
			unit = orgs[0].Units[0].Name
		}
		return [2]string{orgs[0].Name, unit}
	}
	return proj(loaded) == proj(fresh)
}

// mergeTitles keeps the loaded set whole when the flat JobTitle/Role scalars
// still project from it (last title/role of each kind, matching applyTitles),
// and takes the fresh derivation otherwise.
func mergeTitles(loaded, fresh []contactmodel.Title) []contactmodel.Title {
	if titlesProjectionEqual(loaded, fresh) {
		return loaded
	}
	return fresh
}

func titlesProjectionEqual(loaded, fresh []contactmodel.Title) bool {
	proj := func(titles []contactmodel.Title) [2]string {
		var title, role string
		for _, t := range titles {
			switch t.Kind {
			case "title":
				title = t.Name
			case "role":
				role = t.Name
			}
		}
		return [2]string{title, role}
	}
	return proj(loaded) == proj(fresh)
}

// mergeAnniversaries keeps the loaded set whole when the flat Birthday/
// Anniversary scalars still project from it (the birth/wedding dates
// formatted exactly as DeriveProjection formats them), and takes the fresh
// derivation otherwise — so anniversary ids and places survive a plain save.
func mergeAnniversaries(loaded, fresh []contactmodel.Anniversary) []contactmodel.Anniversary {
	if anniversariesProjectionEqual(loaded, fresh) {
		return loaded
	}
	return fresh
}

func anniversariesProjectionEqual(loaded, fresh []contactmodel.Anniversary) bool {
	proj := func(anns []contactmodel.Anniversary) [2]string {
		var birth, wedding string
		for _, a := range anns {
			formatted := formatAnniversaryForMerge(a.Date)
			switch a.Kind {
			case "birth":
				birth = formatted
			case "wedding":
				wedding = formatted
			}
		}
		return [2]string{birth, wedding}
	}
	return proj(loaded) == proj(fresh)
}

// formatAnniversaryForMerge renders an AnniversaryDate the way the flat
// Birthday/Anniversary scalars are rendered, without duplicating
// contactmodel's formatting logic: DeriveProjection is the single existing
// implementation (the same trick applyAnniversaries already uses for the
// wedding date), so reuse it via a one-entry temporary Record.
func formatAnniversaryForMerge(d contactmodel.AnniversaryDate) string {
	proj := contactmodel.DeriveProjection(&contactmodel.Record{Card: contactmodel.Card{
		Anniversaries: []contactmodel.Anniversary{{Kind: "birth", Date: d}},
	}})
	return proj.Birthday
}

// mergeMedia splits the media by kind. Photo entries bridge Contact.Photo/
// PhotoThumbnail and are normally flat-owned: a fresh (flat-derived) photo
// entry always wins, and a loaded photo entry is dropped on the assumption
// buildMedia re-derives it from the flat columns. Logo and sound entries
// have no flat home and are preserved from loaded unconditionally.
//
// The exception is a loaded photo entry whose URI is a remote http(s) URL
// that has not been downloaded to the photo store yet (Contact.Photo empty,
// so buildMedia emits no fresh photo entry): it is preserved even though
// fresh has none. Such an entry is a *transient reference* — every ingestion
// path resolves it to flat state eventually (applyMedia fetches + downloads
// it when photoDir is set; the photoDir=="" import callers run their own
// extractPhotoFromRecord/FetchPhotoFromURL/SaveContactPhoto pipeline) — but
// until that happens it must ride through a plain db.Save intact rather than
// being silently lost (same bug class as CLAUDE.md backend trap #3 / T75;
// ADR 0012 INV-D8). A data: URI or a relative/local pointer IS the flat
// projection, so its absence from fresh means the flat photo was cleared —
// that delete is honoured and the entry still dropped. Once the URL is
// downloaded, fresh carries a data: photo entry, freshHasPhoto is true, and
// it replaces the remote-URL entry (its element ID is lost then, exactly as
// happens for any photo today).
func mergeMedia(loaded, fresh []contactmodel.Resource) []contactmodel.Resource {
	result := make([]contactmodel.Resource, 0, len(fresh)+len(loaded))
	freshHasPhoto := false
	for _, r := range fresh {
		if r.Kind == "photo" {
			result = append(result, r)
			freshHasPhoto = true
		}
	}
	for _, r := range loaded {
		switch {
		case r.Kind != "photo":
			result = append(result, r)
		case !freshHasPhoto && loadedPhotoHasNoFlatHome(r):
			result = append(result, r)
		}
	}
	return result
}

// loadedPhotoHasNoFlatHome reports whether a loaded photo Resource is a
// remote http(s) reference not yet downloaded to the photo store — the one
// case mergeMedia preserves when fresh has no photo entry. DecodePhotoURI is
// the single definition of "remote photo URI" (a non-empty url return means
// the value is an http:// or https:// reference, not embedded data:).
func loadedPhotoHasNoFlatHome(r contactmodel.Resource) bool {
	_, _, remoteURL := photostore.DecodePhotoURI(r.URI, r.MediaType)
	return remoteURL != ""
}

// The projection functions below are the pure flat projections of a neutral
// card entry — the inverse of the corresponding buildX in contact_record.go,
// and the mirror of the applyX functions in contact_record_reverse.go. Each
// returns exactly the flat struct the flat side round-trips through, so two
// card entries "project equal" iff their flat form is indistinguishable.
func projectEmail(e contactmodel.Email) ContactEmail {
	return ContactEmail{Type: e.Label, Value: e.Address}
}

func projectPhone(p contactmodel.Phone) ContactPhone {
	return ContactPhone{Type: p.Label, Value: p.Number}
}

func projectImpp(s contactmodel.OnlineService) ContactIMPP {
	return ContactIMPP{Type: s.Service, Value: s.URI}
}

func projectLink(r contactmodel.Resource) ContactURL {
	return ContactURL{Type: r.Label, Value: r.URI}
}

func projectAddress(a contactmodel.Address) ContactAddress {
	return contactAddressFromNeutral(a)
}

// RestoreFlatStateFrom overwrites dst's flat, snapshot-carried fields with
// src's — the exact set an audit before-snapshot records (T18): everything
// json-tagged on Contact except the association collections, which are
// relationships, not flat state. json:"-" fields (PhotoThumbnail, VCardUID,
// VCardExtra, ETag, FN, Org, AddressesFlat) never appear in a snapshot, so
// they are deliberately left untouched — copying a zero value over them
// would clear real data undo never saw.
//
// This is the T75 stopgap for the audit Undo button (undoContact in
// controllers/audit_controller.go): restoring flat state is all a snapshot
// can express, and it lets BeforeSave's merge carry the Card-only members
// (SpeakToAs, PersonalInfo, unprojected address components,
// CRMEnvelope.Kind) that no snapshot has ever captured through the save.
func (dst *Contact) RestoreFlatStateFrom(src *Contact) {
	if dst == nil || src == nil {
		return
	}
	dst.Firstname = src.Firstname
	dst.Lastname = src.Lastname
	dst.Nickname = src.Nickname
	dst.Gender = src.Gender
	dst.Email = src.Email
	dst.Phone = src.Phone
	dst.Birthday = src.Birthday
	dst.Photo = src.Photo
	dst.Address = src.Address
	dst.HowWeMet = src.HowWeMet
	dst.WorkInformation = src.WorkInformation
	dst.ContactInformation = src.ContactInformation
	dst.Circles = src.Circles
	dst.Emails = src.Emails
	dst.Phones = src.Phones
	dst.Addresses = src.Addresses
	dst.URLs = src.URLs
	dst.IMPPs = src.IMPPs
	dst.Prefix = src.Prefix
	dst.MiddleName = src.MiddleName
	dst.Suffix = src.Suffix
	dst.Organization = src.Organization
	dst.Department = src.Department
	dst.JobTitle = src.JobTitle
	dst.Role = src.Role
	dst.Anniversary = src.Anniversary
	dst.Archived = src.Archived
}
