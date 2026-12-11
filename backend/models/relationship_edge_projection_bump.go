package models

import "gorm.io/gorm"

// Relationship edge -> contact revision (issue #3447).
//
// A confirmed, normal-sensitivity edge is projected into BOTH endpoints'
// served cards as RELATED (projectRelationshipEdges). It lives in no contact
// row, so writing one changes what a CardDAV client would download without
// touching the contacts. Like the entity projection (entity_projection_bump.go)
// the writer must therefore bump both endpoints' revision/ETag/updated_at, or
// clients never refetch and an If-Match PUT made from a stale view is accepted
// (ADR 0008).
//
// The bump is gated on the edge being *projected* before or after the write
// (status confirmed AND sensitivity normal, the sync view's filter), so a
// suggested edge, a private/secret one, or an edit that stays unprojected
// moves nothing. Household membership is not projected into the card
// (RecordForContactForSync never fills Card.Members), so it needs no bump.
//
// Scope: single-row writes (Create/Save/Delete of a loaded row), which is how
// the controllers and importers write edges. Bulk deletes (contact delete
// cascade, merge, account delete) fire these hooks on a zero-value receiver and
// are not covered here.

// projectsToSync reports whether the edge appears in the served (normal
// sensitivity) card of its endpoints.
func (r *RelationshipEdge) projectsToSync() bool {
	return r.Status == RelationshipStatusConfirmed &&
		(r.Sensitivity == "" || r.Sensitivity == RelationshipSensitivityNormal)
}

// capturePriorProjection records, before an update, whether the stored row was
// projected and which endpoints it touched.
func (r *RelationshipEdge) capturePriorProjection(tx *gorm.DB) error {
	r.priorProjected, r.priorSourceID, r.priorTargetID = false, "", ""
	if r.ID == "" {
		return nil
	}
	var prior RelationshipEdge
	err := tx.Session(&gorm.Session{NewDB: true}).
		Select("source_id", "target_id", "status", "sensitivity").
		Where("id = ? AND user_id = ?", r.ID, r.UserID).Limit(1).Find(&prior).Error
	if err != nil {
		return err
	}
	r.priorProjected = prior.projectsToSync()
	r.priorSourceID, r.priorTargetID = prior.SourceID, prior.TargetID
	return nil
}

// bumpEndpoints bumps the live contacts at both endpoints (current and prior).
func (r *RelationshipEdge) bumpEndpoints(tx *gorm.DB) error {
	seen := map[string]bool{}
	var uids []string
	for _, uid := range []string{r.SourceID, r.TargetID, r.priorSourceID, r.priorTargetID} {
		if uid != "" && !seen[uid] {
			seen[uid] = true
			uids = append(uids, uid)
		}
	}
	if len(uids) == 0 {
		return nil
	}
	return bumpContactRevisions(tx.Session(&gorm.Session{NewDB: true}), r.UserID, uids)
}

// AfterCreate bumps both endpoints when the new edge is projected.
func (r *RelationshipEdge) AfterCreate(tx *gorm.DB) error {
	if !r.projectsToSync() {
		return nil
	}
	return r.bumpEndpoints(tx)
}

// AfterUpdate bumps both endpoints (and the previous ones, if the edge was
// repointed) when the edge was or is projected.
func (r *RelationshipEdge) AfterUpdate(tx *gorm.DB) error {
	if !r.projectsToSync() && !r.priorProjected {
		return nil
	}
	return r.bumpEndpoints(tx)
}

// AfterDelete bumps both endpoints when the deleted edge was projected. A bulk
// delete arrives on a zero-value receiver and is skipped (no endpoints known).
func (r *RelationshipEdge) AfterDelete(tx *gorm.DB) error {
	if !r.projectsToSync() {
		return nil
	}
	return r.bumpEndpoints(tx)
}
