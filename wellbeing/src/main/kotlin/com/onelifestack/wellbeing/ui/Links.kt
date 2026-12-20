package com.onelifestack.wellbeing.ui

/**
 * The web pages Settings opens: what Google Play asks an app with accounts to offer from inside the app (the privacy
 * policy, and where to delete the account). The account itself is deleted on the accounts page, with its password.
 */
object Links {
    /** One policy for every OneLifeStack product; its section 5 is this app's sync, section 14 deleting. */
    const val PRIVACY = "https://onelifestack.com/privacy"
    const val PRIVACY_TITLE = "Privacy policy"
    const val DELETE_ACCOUNT_TITLE = "Delete your account"
    const val DELETE_ACCOUNT_SUPPORT = "Opens your account page. Choose Personal info, then Delete account."

    /** The account's own page on the accounts host this build signs in at ([base]; the debug build's differs). */
    fun account(base: String): String = base.trimEnd('/') + "/account"

    /** No browser to open [url] with: the address is said instead, so it can be opened elsewhere. */
    fun noBrowser(url: String) = "There's no browser on this ${Device.word}. Open ${url.removePrefix("https://")} on another device."
}
