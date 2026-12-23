package com.jarvis.jarvis_device.policy

/** Decides which apps JARVIS may open, read or use: only those the user has ticked. */
internal class AppGate(
    private val store: SafetyStore,
    private val installed: () -> List<App>,
    private val handlesPayments: () -> Set<String>,
) {
    /** Every app on the phone, and whether it can never be allowed. */
    fun list(): List<Pair<App, Boolean>> {
        val payments = handlesPayments()
        return installed().sortedBy { it.label.lowercase() }.map { it to isProtected(it, payments) }
    }

    /** The app the user means, or an error saying why it stays closed. */
    fun find(spoken: String): App {
        val app = bestMatch(spoken, installed())
            ?: throw ToolError("app_not_found", "I could not find an app called $spoken.")
        check(app)
        return app
    }

    /** Whether JARVIS may open, read or use [app]. Throws when it may not. */
    fun check(app: App) {
        // Checked every time, in case the app changed after it was ticked.
        refuseProtected(app)
        if (app.packageName !in store.allowedApps) {
            throw ToolError(
                "app_not_allowed",
                "${app.label} is not on your app list. You can add it in Safety.",
            )
        }
    }

    /** Installed apps that hold every one of [words] in their name, except protected ones. */
    fun named(words: List<String>) = list().filter { (app, isProtected) ->
        !isProtected && words.all { app.label.contains(it, ignoreCase = true) }
    }.map { (app, _) -> app.label }

    /** The names of the apps the user has ticked. */
    fun allowed() = list().filter { (app, isProtected) -> !isProtected && isAllowed(app) }
        .map { (app, _) -> app.label }

    fun isAllowed(app: App) = app.packageName in store.allowedApps && !isProtected(app)

    fun isProtected(app: App) = isProtected(app, handlesPayments())

    fun refuseProtected(app: App) {
        if (isProtected(app)) {
            throw ToolError("protected_app", "${app.label} is protected, so I do not use it.")
        }
    }

    companion object {
        /**
         * Money, passwords, codes and the parts of Android that change
         * permissions or install apps.
         */
        private val PROTECTED = setOf(
            "com.google.android.apps.nbu.paisa.user", "com.phonepe.app", "net.one97.paytm",
            "in.org.npci.upiapp", "com.dreamplug.androidapp",
            "com.google.android.apps.walletnfcrel", "com.google.android.apps.authenticator2",
            "com.azure.authenticator", "com.authy.authy", "com.beemdevelopment.aegis",
            "com.x8bit.bitwarden", "com.onepassword.android", "com.lastpass.lpandroid",
            "com.dashlane", "com.kunzisoft.keepass.free", "proton.android.pass",
            "com.android.settings", "com.android.vending", "com.android.systemui",
            "com.android.packageinstaller", "com.google.android.packageinstaller",
            "com.android.permissioncontroller", "com.google.android.permissioncontroller",
            "com.jarvis.jarvis_mobile",
        )
        private val PROTECTED_WORDS = listOf("bank", "upi", "authenticator", "password", "wallet")

        // These also take payments. Their payment screens stay off limits.
        private val CHAT_APPS = setOf("com.whatsapp", "com.whatsapp.w4b")

        fun isWhatsApp(app: App) = app.packageName in CHAT_APPS

        fun isProtected(app: App, handlesPayments: Set<String>): Boolean {
            if (app.packageName in CHAT_APPS) return false
            return app.packageName in PROTECTED || app.packageName in handlesPayments ||
                PROTECTED_WORDS.any {
                    app.label.contains(it, ignoreCase = true) || app.packageName.contains(it)
                }
        }

        private fun plain(text: String) =
            text.lowercase().replace(Regex("[^\\p{L}\\p{M}\\p{N}]+"), "")

        fun bestMatch(spoken: String, apps: List<App>): App? {
            val wanted = plain(spoken).ifEmpty { return null }
            val words = spoken.trim().split(Regex("\\s+")).size
            // Best kind of match first; the shortest label wins within a kind.
            val kinds = listOf<(String) -> Boolean>(
                { it == wanted },
                { it.startsWith(wanted) },
                { wanted.length >= 3 && it.contains(wanted) },
                // "google maps" for an app labelled "Maps". More words than that
                // are a request, such as "tata motors on groww".
                { it.length >= 4 && words <= 2 && wanted.endsWith(it) },
            )
            val byLength = apps.sortedBy { it.label.length }
            return kinds.firstNotNullOfOrNull { fits -> byLength.find { fits(plain(it.label)) } }
        }
    }
}
