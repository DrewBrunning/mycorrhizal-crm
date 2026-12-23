package config

import (
	"strings"
	"testing"
)

// TestContainerStorageDirectoriesCoverGalleryImages pins the container-side
// contract for every on-disk storage directory the backend writes (ADR 0040,
// issue #3956). The all-in-one image must create a writable gallery-images
// directory under /app/static -- the backend's default IMAGES_DIR is the
// `images` sibling of PROFILE_PHOTO_DIR -- and both entrypoints must chown a
// mounted IMAGES_DIR (and the split backend's ATTACHMENTS_DIR) to the app
// user before dropping privileges.
func TestContainerStorageDirectoriesCoverGalleryImages(t *testing.T) {
	for _, name := range []string{"Dockerfile", "backend/Dockerfile"} {
		dockerfile := repoFile(t, strings.Split(name, "/")...)
		if !strings.Contains(dockerfile, "/app/static/images") {
			t.Errorf("%s does not create /app/static/images", name)
		}
	}

	rootDockerfile := repoFile(t, "Dockerfile")
	if !strings.Contains(rootDockerfile, "chown -R appuser:appgroup /app/data /app/static") {
		t.Error("root Dockerfile does not chown /app/static (with its images subdirectory) to appuser")
	}

	dockerEntrypoint := repoFile(t, "docker", "entrypoint.sh")
	for _, want := range []string{
		`IMAGES_DIR="${IMAGES_DIR:-`,
		`"$IMAGES_DIR"`,
	} {
		if !strings.Contains(dockerEntrypoint, want) {
			t.Errorf("docker/entrypoint.sh does not handle IMAGES_DIR (%q missing)", want)
		}
	}

	backendEntrypoint := repoFile(t, "backend", "entrypoint.sh")
	for _, want := range []string{
		`ATTACHMENTS_DIR="${ATTACHMENTS_DIR:-`,
		`IMAGES_DIR="${IMAGES_DIR:-`,
		`"$ATTACHMENTS_DIR"`,
		`"$IMAGES_DIR"`,
	} {
		if !strings.Contains(backendEntrypoint, want) {
			t.Errorf("backend/entrypoint.sh does not handle storage directories (%q missing)", want)
		}
	}

	if compose := repoFile(t, "docker-compose.yml"); !strings.Contains(compose, ":/app/static/images") {
		t.Error("docker-compose.yml does not mount a persistent volume at /app/static/images")
	}
	if env := repoFile(t, ".env.example"); !strings.Contains(env, "IMAGES_PATH=./images") {
		t.Error(".env.example does not document IMAGES_PATH=./images")
	}
}
