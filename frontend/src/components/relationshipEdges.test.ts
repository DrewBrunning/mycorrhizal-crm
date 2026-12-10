import { describe, expect, test } from 'vitest';
import { RELATIONSHIP_EDGE_TYPE_TOKENS, RELATIONSHIP_EDGE_TYPES } from '../api/relationshipEdges';

// The registry is a hand-maintained mirror of the backend's
// relationship_type_registry.go (frontend trap 4). getEffectiveType() reads
// `inverse` to label the relationship from the other party's page, so a
// one-way or asymmetric entry silently mislabels an edge. Pin the whole
// inverse graph and the symmetric flag, not merely "the inverse exists".
describe('relationship edge registry integrity', () => {
  test('every inverse entry points back at its key', () => {
    expect(RELATIONSHIP_EDGE_TYPE_TOKENS.length).toBeGreaterThan(0);
    for (const key of RELATIONSHIP_EDGE_TYPE_TOKENS) {
      const meta = RELATIONSHIP_EDGE_TYPES[key];
      expect(RELATIONSHIP_EDGE_TYPES[meta.inverse].inverse).toBe(key);
    }
  });

  test('symmetric is true exactly for the self-inverse entries', () => {
    expect(RELATIONSHIP_EDGE_TYPE_TOKENS.length).toBeGreaterThan(0);
    for (const key of RELATIONSHIP_EDGE_TYPE_TOKENS) {
      const meta = RELATIONSHIP_EDGE_TYPES[key];
      expect(meta.symmetric).toBe(meta.inverse === key);
    }
  });
});
