package se.trackky.icons

import org.junit.Assert.assertEquals
import org.junit.Test

class IconCropTest {
    private val v = 300f

    @Test
    fun unzoomed_isTheCenteredShortSide() {
        assertEquals(CropRect(100, 0, 200), IconCrop.rect(400, 200, 1f, 0f, 0f, v))
        assertEquals(CropRect(0, 100, 200), IconCrop.rect(200, 400, 1f, 0f, 0f, v))
    }

    @Test
    fun zoomingIn_halvesTheSide_aroundTheCenter() {
        assertEquals(CropRect(150, 50, 100), IconCrop.rect(400, 200, 2f, 0f, 0f, v))
    }

    @Test
    fun panning_movesTheCropTheOtherWay_andIsClamped() {
        // Dragging the image right shows what was to its left.
        val moved = IconCrop.rect(400, 200, 1f, 75f, 0f, v)
        assertEquals(CropRect(50, 0, 200), moved)
        // Far beyond the edge: clamped to the image.
        assertEquals(CropRect(0, 0, 200), IconCrop.rect(400, 200, 1f, 10_000f, 10_000f, v))
        assertEquals(CropRect(200, 0, 200), IconCrop.rect(400, 200, 1f, -10_000f, 0f, v))
    }

    @Test
    fun zoom_isClamped() {
        assertEquals(1f, IconCrop.clampZoom(0.2f), 0f)
        assertEquals(IconCrop.MAX_ZOOM, IconCrop.clampZoom(100f), 0f)
        assertEquals(IconCrop.rect(400, 200, IconCrop.MAX_ZOOM, 0f, 0f, v), IconCrop.rect(400, 200, 99f, 0f, 0f, v))
    }

    @Test
    fun tinyImage_neverProducesAnEmptyOrOutOfBoundsRect() {
        val r = IconCrop.rect(1, 1, 8f, 5f, 5f, v)
        assertEquals(CropRect(0, 0, 1), r)
    }
}
