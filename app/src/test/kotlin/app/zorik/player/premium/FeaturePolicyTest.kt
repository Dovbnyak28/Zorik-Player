package app.zorik.player.premium

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The business model, asserted.
 *
 * These tests are meant to fail when someone moves a feature between free and paid - that is the
 * point of them. A failure here is not a bug, it is the table telling you that you changed what
 * the app sells, and asking you to say so out loud.
 */
class FeaturePolicyTest {

    /** The approved boundary: an unpaid install is a working player, including casting. */
    @Test
    fun anUnpaidInstallGetsAWorkingPlayerIncludingChromecast() {
        val free = FeaturePolicy.featuresFor(LicenseTier.FREE)

        assertEquals(
            setOf(Feature.CHROMECAST, Feature.RAW_TS_REMUX, Feature.PIP, Feature.THEMES),
            free,
        )
    }

    /**
     * Casting is free, so the thing that makes casting *work* has to be free with it.
     *
     * Remuxing is the fallback for a receiver that cannot play a stream directly. It engages by
     * itself, deep in the cast path, with no user action to put a paywall in front of - so selling
     * it would not have produced a paywall at all, only a free user whose casting silently failed
     * on some channels and worked on others. It was listed as sold and gated nowhere, which is the
     * shape that nearly shipped; `scripts/check-sold-features-are-gated.sh` is what now refuses it.
     */
    @Test
    fun theFallbackThatMakesFreeCastingWorkIsFreeToo() {
        val free = FeaturePolicy.featuresFor(LicenseTier.FREE)

        assertTrue(Feature.CHROMECAST in free)
        assertTrue("a free feature that only half works is not a free feature", Feature.RAW_TS_REMUX in free)
    }

    @Test
    fun theFeaturesThatAreSoldAreLockedForFree() {
        val free = FeaturePolicy.featuresFor(LicenseTier.FREE)

        assertFalse(Feature.MULTI_PLAYLIST in free)
        assertFalse(Feature.DLNA in free)
        assertFalse(Feature.PARENTAL_CONTROL in free)
        assertFalse(Feature.BACKUP in free)
        assertFalse(Feature.XTREAM in free)
        assertFalse(Feature.CUSTOM_EPG_SOURCE in free)
        assertFalse(Feature.CUSTOM_ICON_SOURCES in free)
    }

    /** Trials from earlier installs no longer bypass the Lite/Premium boundary. */
    @Test
    fun aLegacyTrialGetsOnlyLiteFeatures() {
        assertEquals(FeaturePolicy.featuresFor(LicenseTier.FREE), FeaturePolicy.featuresFor(LicenseTier.TRIAL))
    }

    @Test
    fun everyPaidTierUnlocksEverything() {
        for (tier in listOf(LicenseTier.MONTHLY, LicenseTier.YEARLY, LicenseTier.LIFETIME)) {
            assertEquals("$tier should unlock everything", Feature.entries.toSet(), FeaturePolicy.featuresFor(tier))
        }
    }

    @Test
    fun retiredTesterTiersGetOnlyLiteFeatures() {
        assertEquals(FeaturePolicy.featuresFor(LicenseTier.FREE), FeaturePolicy.featuresFor(LicenseTier.BETA))
        assertEquals(FeaturePolicy.featuresFor(LicenseTier.FREE), FeaturePolicy.featuresFor(LicenseTier.ADMIN))
    }

    /** Every tier has to be answerable - a `when` that grew a gap would otherwise fail at runtime
     * on whichever tier was forgotten. */
    @Test
    fun everyTierHasAnAnswer() {
        for (tier in LicenseTier.entries) {
            FeaturePolicy.featuresFor(tier)
        }
    }

    /** Reserved names must stay locked until something implements them: a flag that reads "unlocked"
     * for a feature with no code behind it is how a paywall accidentally advertises nothing. */
    @Test
    fun reservedFeaturesAreNotFree() {
        val reserved = listOf(
            Feature.CLOUD_SYNC, Feature.SMART_SEARCH, Feature.RECORDING,
            Feature.NAS, Feature.SMB, Feature.WEBDAV,
            Feature.PLEX, Feature.JELLYFIN, Feature.EMBY,
        )
        val free = FeaturePolicy.featuresFor(LicenseTier.FREE)
        for (feature in reserved) {
            assertTrue("$feature must not be free", feature !in free)
        }
    }
}
