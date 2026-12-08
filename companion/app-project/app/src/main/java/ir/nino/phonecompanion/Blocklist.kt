package ir.nino.phonecompanion

/**
 * Hard blocklist from DESIGN.md: banking / payment apps are out of scope.
 * The companion must never read, log the content of, or act inside these
 * apps. This is a starter list for v0.1 — extend it on-device once Armin
 * confirms which banking apps he actually has installed. Package names that
 * do not exist on his phone simply never match, so extra entries are safe.
 */
object Blocklist {

    private val blockedPackages = setOf(
        // International wallets / payment apps
        "com.paypal.android.p2pmobile",
        "com.google.android.apps.walletnfcrel",
        "com.samsung.android.spay",
        "com.apple.wallet",

        // Iranian payment apps
        "com.adpdigitalinfo.AbdPay",   // آپ (Asan Pardakht)
        "com.hamrahcard.android",      // همراه کارت
        "ir.sep.spay",                 // سکه / Sep payment family
        "com.pna.sadadpsp",            // سداد (Bank Melli PSP)

        // Iranian mobile banks (starter entries, verify on device)
        "com.bm.mobile",               // همراه بانک ملت (legacy id)
        "ir.bankmellat.mobile",
        "com.bmi.saba",                // صبا / Bank Melli family
        "ir.bmi.bam",                  // بام بانک ملی
        "com.tejaratbank.mobile",
        "com.saderat.mobilebank",
        "com.pasargad.mobilebank",
        "com.saman.mobilebank",
        "com.parsian.mobilebank",
        "com.sepah.mobilebank",
        "com.keshavarzi.mobilebank",
        "com.maskan.mobilebank",
        "com.refah.mobilebank",
        "com.ansar.mobilebank",
        "com.day.mobilebank",
        "com.sina.mobilebank",
        "com.shahr.mobilebank",
        "com.ayandeh.mobilebank"
    )

    fun isBlocked(packageName: CharSequence?): Boolean {
        if (packageName == null) return false
        return blockedPackages.contains(packageName.toString())
    }
}
