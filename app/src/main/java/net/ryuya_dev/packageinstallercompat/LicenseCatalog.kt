package net.ryuya_dev.packageinstallercompat

internal data class LicenseEntry(
    val id: String,
    val title: String,
    val license: String,
    val body: String,
    val version: String = "",
    val notice: String = "",
) {
    val isApp get() = id == "project"

    fun matches(query: String): Boolean =
        listOf(title, id, license, version).any { it.contains(query.trim(), ignoreCase = true) }
}

internal fun parseLicenses(app: String, read: (String) -> String): List<LicenseEntry> {
    val notice = read("THIRD_PARTY_NOTICES.txt")
    val apache = read("Apache-2.0.txt")
    val entries = mutableListOf(LicenseEntry("project", app, "MIT", read("APP_LICENSE.txt")))
    entries += LicenseEntry("androidx", "AndroidX", "Apache-2.0", apache, notice = notice)
    val links = Regex("""(?m)^- \[([^]]+)]\((https://[^)]+)\)""")
    for (link in links.findAll(notice)) {
        val (name, url) = link.destructured
        entries += LicenseEntry(url, name, "Apache-2.0", apache, notice = notice)
    }
    return entries
}
