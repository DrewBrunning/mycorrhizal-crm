package com.mycorrhizal.crm.feature.map

import android.graphics.PointF
import com.mycorrhizal.crm.model.network.LatLng
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.geometry.LatLng as MapLibreLatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Projection
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The MapLibre native renderer cannot load under Robolectric, so the canvas
 * composable itself is exercised through [MapScreenTest]'s replaceable slot.
 * These tests pin the parts that are ours and pure enough to run on the JVM:
 * the source/layer install, the GeoJSON feature set, the selection radius, the
 * camera framing ("selection changes do not re-frame") and the tap hit-test.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ContactMapViewTest {

    private fun point(addressId: String, lat: Double, lng: Double) = MapPoint(
        contactId = 1,
        contactName = "Ada",
        addressId = addressId,
        label = "",
        position = LatLng(lat, lng)
    )

    @Test
    fun `render writes the point set and frames the camera for a new point set`() {
        val map = mockk<MapLibreMap>(relaxed = true)
        val style = mockk<Style>(relaxed = true)
        val source = mockk<GeoJsonSource>(relaxed = true)
        val layer = mockk<CircleLayer>(relaxed = true)
        every { style.getSourceAs<GeoJsonSource>("contacts") } returns source
        every { style.getLayerAs<CircleLayer>("contacts-layer") } returns layer

        val framed = render(
            map,
            style,
            listOf(point("a1", 51.5, -0.12)),
            selectedKey = "1/a1",
            framedFor = null
        )

        assertEquals(listOf("1/a1"), framed)
        verify { source.setGeoJson(any<FeatureCollection>()) }
        verify { layer.setProperties(any()) }
        verify(exactly = 1) { map.moveCamera(any()) }
    }

    @Test
    fun `a selection-only recomposition does not move the camera again`() {
        val map = mockk<MapLibreMap>(relaxed = true)
        val style = mockk<Style>(relaxed = true)
        every { style.getSourceAs<GeoJsonSource>("contacts") } returns null
        every { style.getLayerAs<CircleLayer>("contacts-layer") } returns null

        val framed = render(
            map,
            style,
            listOf(point("a1", 51.5, -0.12)),
            selectedKey = "1/a1",
            framedFor = listOf("1/a1")
        )

        assertEquals(listOf("1/a1"), framed)
        verify(exactly = 0) { map.moveCamera(any()) }
    }

    @Test
    fun `an empty point set never moves the camera`() {
        val map = mockk<MapLibreMap>(relaxed = true)
        val style = mockk<Style>(relaxed = true)
        every { style.getSourceAs<GeoJsonSource>("contacts") } returns null
        every { style.getLayerAs<CircleLayer>("contacts-layer") } returns null

        val framed = render(map, style, emptyList(), selectedKey = null, framedFor = null)

        assertEquals(emptyList<String>(), framed)
        verify(exactly = 0) { map.moveCamera(any()) }
    }

    @Test
    fun `a tap on a feature returns its contact key`() {
        val map = mockk<MapLibreMap>()
        val projection = mockk<Projection>()
        every { map.projection } returns projection
        every { projection.toScreenLocation(any()) } returns PointF(10f, 20f)
        val feature = Feature.fromGeometry(Point.fromLngLat(-0.12, 51.5)).apply {
            addStringProperty("key", "1/a1")
        }
        every { map.queryRenderedFeatures(any<PointF>(), "contacts-layer") } returns
            listOf(feature)

        val key = selectedKeyAt(map, MapLibreLatLng(51.5, -0.12))

        assertEquals("1/a1", key)
    }

    @Test
    fun `a tap that misses every feature returns null`() {
        val map = mockk<MapLibreMap>()
        val projection = mockk<Projection>()
        every { map.projection } returns projection
        every { projection.toScreenLocation(any()) } returns PointF(0f, 0f)
        every { map.queryRenderedFeatures(any<PointF>(), "contacts-layer") } returns emptyList()

        assertNull(selectedKeyAt(map, MapLibreLatLng(0.0, 0.0)))
    }
}
