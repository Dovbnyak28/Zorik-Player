package app.zorik.player.data.premium

import app.zorik.player.BuildConfig

/** Selects the checkout provider. Lite/Premium access is resolved from the licence independently
 * of this flag.
 *
 * Live only in the `play` build type (see `PLAY_BILLING_LIVE` in app/build.gradle.kts): Google
 * Play can take payment only from a build it installed, so the sideloaded GitHub APK and debug
 * builds keep [FakeBillingProvider]. It is a compile-time constant,
 * so R8 drops the unused provider from each variant. The `premium_lifetime` product still has to
 * be active in Play Console and verified by a licence tester on a test track before a production
 * rollout; see docs/RELEASING.md.
 *
 * Here rather than in `premium/` because it reads the app's [BuildConfig], and the premium domain
 * depends on nothing outside itself (scripts/check-premium-purity.sh). */
object PremiumAvailability {
    const val STORE_IS_LIVE = BuildConfig.PLAY_BILLING_LIVE
}
