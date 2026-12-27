package com.onelifestack.android.family

/**
 * What an app keeps and where (accounts spec 4.2). Same names as the library's OlsDataKind; this repo has its own copy of
 * the family list (it does not depend on onelifestack-ui), and FamilyCopyTest checks it against a checked-in copy.
 */
enum class OlsDataKind { SENSITIVE, EVERYDAY, LOCAL_ONLY }

/** One OneLifeStack app as people see it: [name] is the launcher label and the name used in copy. */
data class OlsFamilyApp(
    val id: String,
    val name: String,
    val oneLine: String,
    /** The release applicationId (debug builds may add a suffix). */
    val packageName: String,
    val dataKind: OlsDataKind,
)

/**
 * Every OneLifeStack app: the one list of names, packages and one-liners. A copy of onelifestack-ui's `OlsFamily`
 * (docs/NAMES.md there); `src/test/resources/family/family.tsv` is the checked-in copy of that list. Change both
 * together, and the manifest `<queries>`.
 */
object OlsFamily {
    val Main = OlsFamilyApp("onelifestack", "OneLifeStack", "Your OneLifeStack account, and your apps in one place.", "com.onelifestack.app", OlsDataKind.SENSITIVE)
    val Wellbeing = OlsFamilyApp("wellbeing", "My Digital Wellbeing", "See your screen time and set gentle reminders.", "com.onelifestack.wellbeing", OlsDataKind.EVERYDAY)
    val People = OlsFamilyApp("people", "My People", "Remember the people who matter: birthdays, family and notes.", "com.onelifestack.mypeople", OlsDataKind.SENSITIVE)
    val Documents = OlsFamilyApp("documents", "My Documents", "Keep your papers safe and know when they run out.", "com.onelifestack.mydocuments", OlsDataKind.SENSITIVE)
    val Commute = OlsFamilyApp("commute", "My Commute", "Track your trips to work and back.", "com.onelifestack.mycommute", OlsDataKind.SENSITIVE)
    val Garage = OlsFamilyApp("garage", "My Garage", "Look after your vehicles: service, fuel and papers.", "com.onelifestack.mygarage", OlsDataKind.SENSITIVE)
    val Career = OlsFamilyApp("career", "My Career", "Your work history, skills and goals in one place.", "com.onelifestack.mycareer", OlsDataKind.SENSITIVE)
    val Routines = OlsFamilyApp("routines", "My Routines", "Small routines that run your phone for you.", "com.onelifestack.routines", OlsDataKind.LOCAL_ONLY)
    val Files = OlsFamilyApp("files", "My Files", "Find, sort and lock away the files on your phone.", "com.onelifestack.myfiles", OlsDataKind.SENSITIVE)
    val Guides = OlsFamilyApp("guides", "My Playbooks", "Step-by-step playbooks for the things you do.", "com.onelifestack.myguides", OlsDataKind.LOCAL_ONLY)

    /** In the order the family screen lists them: the main app first. */
    val all: List<OlsFamilyApp> = listOf(Main, Wellbeing, People, Documents, Commute, Garage, Career, Routines, Files, Guides)

    /** The app with [packageName], a debug suffix (`.dev`, `.debug`) allowed; null for none of ours. */
    fun byPackage(packageName: String): OlsFamilyApp? =
        all.firstOrNull { packageName == it.packageName } ?: all.firstOrNull { packageName.startsWith(it.packageName + ".") }
}

/** The family screen's lines. Defaults match onelifestack-ui's `OlsFamilyText`. */
object FamilyText {
    const val HEADING = "More from OneLifeStack"
    const val INTRO = "One optional OneLifeStack account works in all of them."
    const val OPEN = "Open"
    const val GET = "Get on Google Play"
    const val THIS_APP = "This app"
}
