package com.phonebird.tele;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Unit tests verifying dynamic rear-lens discovery and slot synthesis across diverse Android OEMs
 * (OPPO, vivo, Samsung, Xiaomi, Pixel, and single-camera fallback devices).
 */
public class LensCatalogTest {

    @Test
    public void vivoX200UltraTopologyProducesThreeLensesWith35mmMainAnd85mmTeleDefault() {
        List<LensCatalog.RawLensInfo> vivo = Arrays.asList(
                new LensCatalog.RawLensInfo("2", 14.0f, true, false, false, 1.0f, 10.0f, 50_000_000L),
                new LensCatalog.RawLensInfo("3", 35.0f, true, true, true, 1.0f, 10.0f, 50_000_000L),
                new LensCatalog.RawLensInfo("4", 85.0f, true, true, true, 1.0f, 10.0f, 200_000_000L)
        );
        LensCatalog.DeviceProfile prof = LensCatalog.buildProfileFromSpecs("0", 0.5f, 30.0f, vivo, true);

        assertEquals(3, prof.lensCount());
        assertEquals("0.4X", prof.getLens(0).shortLabel);
        assertEquals("1X", prof.getLens(1).shortLabel);
        assertEquals("2.4X", prof.getLens(2).shortLabel);
        // Default slot should be the longest telephoto (85mm) for teleconverter / birding use
        assertEquals(85.0f, prof.getSlot(prof.defaultSlotIndex).equivFocalMm, 0.5f);
        assertEquals(StabParams.ACCESS_PHYSICAL_ID, prof.getSlot(prof.defaultSlotIndex).defaultAccessMode);
        assertEquals("4", prof.getSlot(prof.defaultSlotIndex).defaultPhysicalId);
    }

    @Test
    public void samsungHiddenPhysicalIdsRouteCleanlyViaLogicalZoom() {
        // Samsung often exposes physical cameras only inside logical camera "0" (canOpenDirectly = false)
        List<LensCatalog.RawLensInfo> samsung = Arrays.asList(
                new LensCatalog.RawLensInfo("2", 13.0f, false, false, false, 1.0f, 1.0f, 12_000_000L),
                new LensCatalog.RawLensInfo("3", 23.0f, false, true, false, 1.0f, 1.0f, 12_000_000L),
                new LensCatalog.RawLensInfo("4", 69.0f, false, true, false, 1.0f, 1.0f, 10_000_000L),
                new LensCatalog.RawLensInfo("5", 115.0f, false, true, false, 1.0f, 1.0f, 50_000_000L)
        );
        LensCatalog.DeviceProfile prof = LensCatalog.buildProfileFromSpecs("0", 0.6f, 30.0f, samsung, true);

        assertEquals(4, prof.lensCount());
        assertEquals("0.6X", prof.getLens(0).shortLabel);
        assertEquals("1X", prof.getLens(1).shortLabel);
        assertEquals("3X", prof.getLens(2).shortLabel);
        assertEquals("5X", prof.getLens(3).shortLabel);

        // Every slot must use ACCESS_LOGICAL_ZOOM because physical IDs cannot be opened directly
        for (LensCatalog.SlotSpec s : prof.slots) {
            assertEquals(StabParams.ACCESS_LOGICAL_ZOOM, s.defaultAccessMode);
        }
        assertEquals(115.0f, prof.getSlot(prof.defaultSlotIndex).equivFocalMm, 0.5f);
        assertEquals(5.0f, prof.getSlot(prof.defaultSlotIndex).defaultLogicalZoom, 0.1f);
    }

    @Test
    public void xiaomi15UltraFourLensesDeduplicatedAndOrdered() {
        List<LensCatalog.RawLensInfo> xiaomi = Arrays.asList(
                new LensCatalog.RawLensInfo("5", 100.0f, true, true, false, 1.0f, 10.0f, 200_000_000L),
                new LensCatalog.RawLensInfo("2", 23.0f, true, true, false, 1.0f, 10.0f, 50_000_000L),
                new LensCatalog.RawLensInfo("3", 14.0f, true, false, false, 1.0f, 10.0f, 50_000_000L),
                new LensCatalog.RawLensInfo("4", 70.0f, true, true, false, 1.0f, 10.0f, 50_000_000L),
                // Duplicate 23.5mm alias should be deduplicated
                new LensCatalog.RawLensInfo("6", 23.5f, false, true, false, 1.0f, 10.0f, 12_000_000L)
        );
        LensCatalog.DeviceProfile prof = LensCatalog.buildProfileFromSpecs("0", 0.6f, 20.0f, xiaomi, true);

        assertEquals(4, prof.lensCount());
        assertEquals(14.0f, prof.getLens(0).equivFocalMm, 0.5f);
        assertEquals(23.0f, prof.getLens(1).equivFocalMm, 0.5f);
        assertEquals(70.0f, prof.getLens(2).equivFocalMm, 0.5f);
        assertEquals(100.0f, prof.getLens(3).equivFocalMm, 0.5f);
        assertEquals("2", prof.getLens(1).physicalId); // Direct openable kept over duplicate
        assertEquals(100.0f, prof.getSlot(prof.defaultSlotIndex).equivFocalMm, 0.5f);
    }

    @Test
    public void singleLogicalCameraWithWideZoomRangeSynthesizesPresets() {
        List<LensCatalog.RawLensInfo> singleOnly = Collections.singletonList(
                new LensCatalog.RawLensInfo("0", 24.0f, true, true, false, 0.5f, 20.0f, 12_000_000L)
        );
        LensCatalog.DeviceProfile prof = LensCatalog.buildProfileFromSpecs("0", 0.5f, 20.0f, singleOnly, true);

        assertTrue("Expected synthesized zoom presets", prof.lensCount() >= 4);
        assertEquals("0.5X", prof.getLens(0).shortLabel);
        assertEquals("1X", prof.getLens(1).shortLabel);
        assertEquals("3X", prof.getLens(2).shortLabel);
        assertEquals("5X", prof.getLens(3).shortLabel);
    }

    @Test
    public void fallbackProfileIsAlwaysValidAndSafe() {
        LensCatalog.DeviceProfile prof = LensCatalog.createFallbackProfile();
        assertTrue(prof.lensCount() >= 1);
        assertTrue(prof.slotCount() >= 1);
        assertNotNull(prof.getLens(0));
        assertNotNull(prof.getSlot(prof.defaultSlotIndex));
        assertEquals(prof.defaultSlotIndex, prof.normalizeSlot(-99));
        assertEquals(prof.defaultSlotIndex, prof.normalizeSlot(999));
    }

    @Test
    public void yolo11nIsSoleStage1Model() {
        assertEquals(BirdTrackCore.MODEL_YOLO11N, BirdTrackCore.normalizeModelType(0));
        assertEquals(BirdTrackCore.MODEL_YOLO11N, BirdTrackCore.normalizeModelType(BirdTrackCore.MODEL_YOLO11N));
        assertEquals(BirdTrackCore.MODEL_YOLO11N, BirdTrackCore.normalizeModelType(BirdTrackCore.MODEL_EYE_POSE));
        assertEquals("bird_detector_yolo11n.tflite", BirdTrackCore.modelAssetPath(0));
        assertEquals("YOLO11n", BirdTrackCore.modelShortLabel(0));
    }
}
