package compatci

// Some Android unit tests read files outside android/ (the web locale files,
// for the string-parity tests). The `android` path filter must cover every
// such file, or a change to one merges without running the test that reads it
// and breaks main.

import (
	"io/fs"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"go.yaml.in/yaml/v3"
)

// repoRootPath matches a module-relative literal that climbs to the repo root
// (every Gradle module is two levels below android/).
var repoRootPath = regexp.MustCompile(`"\.\./\.\./\.\./([^"]+)"`)

func TestAndroidFilterCoversFilesAndroidTestsRead(t *testing.T) {
	root := filepath.Join("..", "..", "..")
	raw, err := os.ReadFile(filepath.Join(root, ".github", "filters.yaml"))
	require.NoError(t, err)
	var filters map[string][]string
	require.NoError(t, yaml.Unmarshal(raw, &filters))

	covered := func(path string) bool {
		for _, glob := range filters["android"] {
			if prefix, ok := strings.CutSuffix(glob, "**"); ok {
				if strings.HasPrefix(path, prefix) {
					return true
				}
			} else if ok, err := filepath.Match(glob, path); err == nil && ok {
				return true
			}
		}
		return false
	}

	found := 0
	err = filepath.WalkDir(filepath.Join(root, "android"), func(file string, d fs.DirEntry, err error) error {
		if err != nil {
			return err
		}
		if d.IsDir() {
			if d.Name() == "build" || d.Name() == ".gradle" {
				return fs.SkipDir
			}
			return nil
		}
		if !strings.HasSuffix(file, ".kt") || !strings.Contains(filepath.ToSlash(file), "/src/test/") {
			return nil
		}
		source, err := os.ReadFile(file)
		if err != nil {
			return err
		}
		for _, m := range repoRootPath.FindAllStringSubmatch(string(source), -1) {
			// A templated name ($locale) stands for any file in its directory.
			path := strings.ReplaceAll(m[1], "$locale", "en")
			found++
			assert.True(t, covered(path), "%s reads %s, which the android filter in .github/filters.yaml does not match", file, m[1])
		}
		return nil
	})
	require.NoError(t, err)
	assert.NotZero(t, found, "no repo-root reads found; the pattern is stale")
}
