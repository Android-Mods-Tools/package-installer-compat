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
    // NOTICE の各行を配布物の台帳として読み、対象ライブラリの本文と帰属だけを表示する。
    val link = Regex("""\[([^]]+)]\((https://[^)]+)\)""")
    for (row in notice.lineSequence().filter { it.startsWith("| [") }) {
        val (project, artifact, version, license, attribution) = row.trim('|').split('|').map { it.trim() }
        val (title, url) = requireNotNull(link.matchEntire(project)).destructured
        val body = when (license) {
            "Apache-2.0" -> apache
            "MIT" -> read("xposed-runtime-kit-MIT.txt")
            "Apache-2.0 / LGPL-3.0" -> listOf(
                apache, read("DexKit-Core-LGPL-3.0.txt"), read("GPL-3.0.txt"),
            ).joinToString("\n\n")
            else -> error("未登録のライセンスです: $license")
        }
        entries += LicenseEntry(artifact, title, license, body, version, "$attribution\n\n$url")
    }
    return entries
}
