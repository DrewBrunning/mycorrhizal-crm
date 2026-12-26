package main

import (
	"os"
	"reflect"
	"regexp"
	"strconv"
	"strings"
	"testing"

	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// TestWebhookEventsContract pins issue #4103: the WebhookInput validate tag
// (oneof + max), the OpenAPI WebhookInput.events enum + maxItems, and the web
// settings form's SUPPORTED_EVENTS list all describe the same accepted events.
func TestWebhookEventsContract(t *testing.T) {
	field, ok := reflect.TypeOf(models.WebhookInput{}).FieldByName("Events")
	require.True(t, ok, "models.WebhookInput must have an Events field")

	var (
		oneof      []string
		maxEvents  int
		foundMax   bool
		foundOneof bool
	)
	for _, part := range strings.Split(field.Tag.Get("validate"), ",") {
		switch {
		case strings.HasPrefix(part, "max="):
			n, err := strconv.Atoi(strings.TrimPrefix(part, "max="))
			require.NoError(t, err, "WebhookInput.Events max= must be an integer")
			maxEvents = n
			foundMax = true
		case strings.HasPrefix(part, "oneof="):
			oneof = strings.Fields(strings.TrimPrefix(part, "oneof="))
			foundOneof = true
		}
	}
	require.True(t, foundOneof, "WebhookInput.Events validate tag must have a oneof list")
	require.True(t, foundMax, "WebhookInput.Events validate tag must have a max bound")
	require.NotEmpty(t, oneof)
	require.Len(t, oneof, 17, "the accepted webhook event list is 17 events")
	assert.Equal(t, len(oneof), maxEvents, "the DTO max= bound must equal the number of oneof events")

	doc := loadOpenAPIDoc(t)
	schemaRef := doc.Components.Schemas["WebhookInput"]
	require.NotNil(t, schemaRef, "openapi.yaml must define WebhookInput")
	eventsRef := schemaRef.Value.Properties["events"]
	require.NotNil(t, eventsRef, "WebhookInput must document events")
	eventsSchema := eventsRef.Value
	require.NotNil(t, eventsSchema.Items, "WebhookInput.events must define items")
	require.NotNil(t, eventsSchema.Items.Value, "WebhookInput.events.items must be a schema")
	require.NotNil(t, eventsSchema.MaxItems, "WebhookInput.events must declare maxItems")

	openapiEnum := make([]string, 0, len(eventsSchema.Items.Value.Enum))
	for _, v := range eventsSchema.Items.Value.Enum {
		s, ok := v.(string)
		require.True(t, ok, "WebhookInput.events enum entry %v must be a string", v)
		openapiEnum = append(openapiEnum, s)
	}
	assert.Len(t, openapiEnum, 17, "the OpenAPI event enum is 17 events")
	assert.Equal(t, len(oneof), int(*eventsSchema.MaxItems), "openapi maxItems must equal the number of accepted events")
	assert.ElementsMatch(t, oneof, openapiEnum, "the OpenAPI event enum must match the DTO oneof list")

	raw, err := os.ReadFile("../frontend/src/components/WebhooksSettings.tsx")
	require.NoError(t, err)
	blockRE := regexp.MustCompile(`(?s)const SUPPORTED_EVENTS\s*=\s*\[(.*?)\]`)
	block := blockRE.FindSubmatch(raw)
	require.Len(t, block, 2, "could not find SUPPORTED_EVENTS in WebhooksSettings.tsx")
	itemRE := regexp.MustCompile(`'([^']+)'`)
	matches := itemRE.FindAllSubmatch(block[1], -1)
	webEvents := make([]string, 0, len(matches))
	for _, m := range matches {
		webEvents = append(webEvents, string(m[1]))
	}
	require.NotEmpty(t, webEvents)
	assert.Len(t, webEvents, len(oneof), "the web SUPPORTED_EVENTS list must have the same events as the DTO")
	assert.ElementsMatch(t, oneof, webEvents, "the web SUPPORTED_EVENTS list must match the DTO oneof list")
}
