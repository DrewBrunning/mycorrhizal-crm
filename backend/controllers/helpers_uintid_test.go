package controllers

import (
	"strconv"
	"testing"
)

func TestParseUintID_BoundsAndMalformed(t *testing.T) {
	if got, ok := parseUintID("42"); !ok || got != 42 {
		t.Fatalf("parseUintID(42) = (%d, %v)", got, ok)
	}
	max := strconv.FormatUint(uint64(^uint(0)), 10)
	if got, ok := parseUintID(max); !ok || got != ^uint(0) {
		t.Fatalf("parseUintID(max uint) = (%d, %v)", got, ok)
	}
	for _, bad := range []string{"", "-1", "abc", "1.5", "18446744073709551616", "99999999999999999999"} {
		if _, ok := parseUintID(bad); ok {
			t.Fatalf("parseUintID(%q) accepted", bad)
		}
	}
}
