package ch.monassistant.accessibility

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SensitiveAppGuardTest {

    @Test
    fun `blocks Swiss banking and TWINT packages`() {
        val swissApps = listOf(
            "com.ubs.swidKXJ.android",
            "com.ubs.mobilebanking.android",
            "ch.postfinance.android",
            "ch.postfinance.twint.android",
            "ch.bcge.mobile",
            "ch.bcge.twint",
            "ch.raiffeisen.android",
            "ch.raiffeisen.phototan",
            "ch.migrosbank.mbanking",
            "ch.twint.payment",
            "ch.zkb.slv.mobile.client.android",
            "ch.neon.app",
            "ch.yuh.app",
            "com.swissquote.android.mobile",
            "ch.viseca.one"
        )
        swissApps.forEach { pkg ->
            assertTrue("Expected $pkg to be blocked", SensitiveAppGuard.isSensitivePackage(pkg))
            assertTrue("Expected $pkg screen to be sensitive", SensitiveAppGuard.isSensitiveScreen(pkg, false))
        }
    }

    @Test
    fun `blocks global fintech and password manager packages`() {
        val globalApps = listOf(
            "com.revolut.revolut",
            "com.transferwise.android",
            "com.paypal.android.p2pmobile",
            "com.agilebits.onepassword",
            "com.x8bit.bitwarden",
            "keepass2android.keepass2android",
            "com.kunzisoft.keepass.pro",
            "com.samsung.android.samsungpass",
            "com.samsung.android.authfw",
            "com.google.android.gms.auth",
            "com.google.android.apps.authenticator2",
            "proton.android.pass",
            "ch.swissid.mobile"
        )
        globalApps.forEach { pkg ->
            assertTrue("Expected $pkg to be blocked", SensitiveAppGuard.isSensitivePackage(pkg))
        }
    }

    @Test
    fun `blocks dynamic twint and banking package variants case-insensitively`() {
        assertTrue(SensitiveAppGuard.isSensitivePackage("  CH.BANKCANTONAL.TWINT  "))
        assertTrue(SensitiveAppGuard.isSensitivePackage("ch.cantonal.ebanking.app"))
        assertTrue(SensitiveAppGuard.isSensitivePackage("com.ubs.somethingnew"))
    }

    @Test
    fun `allows normal messaging email and browser packages unless password field is focused`() {
        val safeApps = listOf(
            "com.google.android.gm",
            "com.samsung.android.email.provider",
            "com.whatsapp",
            "com.samsung.android.messaging",
            "com.android.chrome",
            "ch.monassistant"
        )
        safeApps.forEach { pkg ->
            assertFalse("Expected $pkg not to be blocked", SensitiveAppGuard.isSensitivePackage(pkg))
            assertFalse(SensitiveAppGuard.isSensitiveScreen(pkg, hasFocusedPasswordField = false))
            assertTrue(SensitiveAppGuard.isSensitiveScreen(pkg, hasFocusedPasswordField = true))
        }
    }

    @Test
    fun `handles null and blank package names safely`() {
        assertFalse(SensitiveAppGuard.isSensitivePackage(null))
        assertFalse(SensitiveAppGuard.isSensitivePackage("   "))
        assertFalse(SensitiveAppGuard.isSensitiveScreen(null, hasFocusedPasswordField = false))
        assertTrue(SensitiveAppGuard.isSensitiveScreen(null, hasFocusedPasswordField = true))
    }
}
