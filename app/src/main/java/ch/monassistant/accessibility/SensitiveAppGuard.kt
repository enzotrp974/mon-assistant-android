package ch.monassistant.accessibility

/**
 * Blocks accessibility capture, RAM caching, and floating overlay display
 * on banking, payment, authentication, and password-manager screens.
 */
object SensitiveAppGuard {

    val blockedPackages: Set<String> = setOf(
        // Swiss Banks & Payment Apps
        "com.ubs.swidkxj.android",
        "com.ubs.paymit.android",
        "com.ubs.mobilebanking.android",
        "ch.ubs.mobilebanking",
        "ch.ubs.access",
        "ch.ubs.twint",
        "ch.postfinance.android",
        "ch.postfinance.twint.android",
        "ch.bcge.mobile",
        "ch.bcge.netbanking",
        "ch.bcge.twint",
        "ch.bcge.cronto",
        "ch.raiffeisen.android",
        "ch.raiffeisen.phototan",
        "ch.raiffeisen.twint",
        "ch.migrosbank.mbanking",
        "ch.migrosbank.access",
        "ch.migrosbank.twint",
        "ch.twint.payment",
        "ch.twint.wallet",
        "ch.zkb.slv.mobile.client.android",
        "ch.zkb.access",
        "ch.zkb.twint",
        "ch.bcv.bcvnet.android",
        "ch.bcv.twint",
        "ch.cs.twint",
        "com.csg.cs.dmb",
        "com.csg.cs.snb",
        "com.swissquote.android.mobile",
        "ch.neon.app",
        "ch.neon.free",
        "ch.yuh.app",
        "ch.cler.zak",
        "com.alpian.app",
        "com.radicant.app",
        "ch.valiant.mobile",
        "ch.valiant.twint",
        "ch.viseca.one",
        "ch.swisscard.app",
        "ch.corner.icorner",
        "ch.cembra.app",
        "com.pictet.connect",
        "com.lombardodier.mylombard",

        // Global Banking, Fintech & Crypto
        "com.revolut.revolut",
        "com.revolut.business",
        "com.transferwise.android",
        "de.number26.android",
        "co.uk.getmondo",
        "com.paypal.android.p2pmobile",
        "com.coinbase.android",
        "com.binance.dev",
        "com.ledger.live",
        "com.myklarnapayments",
        "com.squareup.cash",

        // Password Managers, Biometrics & 2FA
        "com.agilebits.onepassword",
        "com.onepassword.android",
        "com.x8bit.bitwarden",
        "keepass2android.keepass2android",
        "keepass2android.keepass2android_nonet",
        "com.kunzisoft.keepass.free",
        "com.kunzisoft.keepass.pro",
        "com.android.keepass",
        "com.dashlane",
        "com.lastpass.lpandroid",
        "proton.android.pass",
        "com.nordpass.android.app.password.manager",
        "com.samsung.android.samsungpass",
        "com.samsung.android.samsungpassautofill",
        "com.samsung.android.authfw",
        "com.samsung.android.biometrics.app.setting",
        "com.google.android.apps.authenticator2",
        "com.google.android.gms.auth",
        "com.android.credentialmanager",
        "com.authy.authy",
        "com.azure.authenticator",
        "com.duosecurity.duomobile",
        "com.okta.android.auth",
        "ch.swissid.mobile",
        "ch.admin.agov.app"
    )

    private val blockedPrefixes: List<String> = listOf(
        "com.ubs.",
        "ch.postfinance.",
        "ch.bcge.",
        "ch.raiffeisen.",
        "ch.migrosbank.",
        "ch.swissquote.",
        "ch.viseca.",
        "ch.swisscard.",
        "ch.neon.",
        "ch.yuh.",
        "com.revolut.",
        "com.transferwise.",
        "com.agilebits.",
        "com.x8bit.bitwarden",
        "keepass2android.",
        "com.kunzisoft.keepass",
        "com.samsung.android.samsungpass",
        "proton.android.pass",
        "com.google.android.gms.auth"
    )

    fun isSensitivePackage(packageName: String?): Boolean {
        val pkg = packageName?.trim()?.lowercase().orEmpty()
        if (pkg.isEmpty()) return false
        if (pkg in blockedPackages) return true
        if (blockedPrefixes.any { pkg.startsWith(it) }) return true

        return pkg.endsWith(".twint") ||
            pkg.contains(".twint.") ||
            pkg.endsWith(".phototan") ||
            pkg.contains(".ebanking") ||
            pkg.contains(".netbanking") ||
            pkg.contains(".mobilebanking") ||
            pkg.contains(".passwordmanager")
    }

    fun isSensitiveScreen(
        packageName: String?,
        hasFocusedPasswordField: Boolean = false
    ): Boolean {
        return hasFocusedPasswordField || isSensitivePackage(packageName)
    }
}
