package main

import (
	"bytes"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"mycorrhizal/internal/gittest"
)

func TestMain(m *testing.M) { os.Exit(gittest.Main(m)) }

func TestRunExitCodes(t *testing.T) {
	dir := t.TempDir()
	var stdout, stderr bytes.Buffer
	if code := run(t.Context(), []string{"-root", dir}, &stdout, &stderr); code != 2 {
		t.Errorf("outside a repository: code %d, want 2", code)
	}
	if code := run(t.Context(), []string{"-nope"}, &stdout, &stderr); code != 2 {
		t.Errorf("bad flag: code %d, want 2", code)
	}

	registry := filepath.Join(dir, "backend", "internal", "schemafixture")
	if err := os.MkdirAll(registry, 0o750); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(registry, "releases.go"), []byte("package schemafixture\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	gittest.Run(t, dir, "init", "-q", "-b", "main")
	gittest.Run(t, dir, "config", "user.name", "Test")
	gittest.Run(t, dir, "config", "user.email", "test@example.com")
	gittest.Run(t, dir, "add", "-A")
	gittest.Run(t, dir, "commit", "-q", "-m", "release")
	gittest.Run(t, dir, "tag", "v99.0.0")

	stdout.Reset()
	stderr.Reset()
	if code := run(t.Context(), []string{"-root", dir}, &stdout, &stderr); code != 1 {
		t.Errorf("unrecorded release: code %d, want 1 (%s)", code, stderr.String())
	}
	if !strings.Contains(stdout.String(), "v99.0.0:") {
		t.Errorf("findings do not name the tag:\n%s", stdout.String())
	}
}
