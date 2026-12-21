package models

import (
	"context"
	"testing"

	"github.com/stretchr/testify/assert"
)

func TestWithAuditDetail_EmptyIsNoop(t *testing.T) {
	ctx := context.Background()
	assert.Equal(t, ctx, WithAuditDetail(ctx, nil))
	assert.Equal(t, ctx, WithAuditDetail(ctx, map[string]any{}))
}

func TestMergeAuditDetailJSON(t *testing.T) {
	assert.Equal(t, "not json", mergeAuditDetailJSON("not json", map[string]any{"via": "test"}))
	assert.Equal(t, "null", mergeAuditDetailJSON("null", map[string]any{"via": "test"}))
	assert.Equal(t, "{}", mergeAuditDetailJSON("{}", map[string]any{"bad": func() {}}), "marshal failure returns the original")

	merged := mergeAuditDetailJSON(`{"via":"original","id":1}`, map[string]any{"via": "household_apply_address", "household_id": "hh-1"})
	assert.JSONEq(t, `{"via":"original","id":1,"household_id":"hh-1"}`, merged)
}
