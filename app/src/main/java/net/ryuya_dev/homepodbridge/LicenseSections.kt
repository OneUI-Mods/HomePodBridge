package net.ryuya_dev.homepodbridge

internal object LicenseSections {
    private val headings =
        listOf(
            "sender" to "airplay 2 sender (c++)",
            "runtime" to "HOMEPOD BRIDGE RUNTIME COMPONENTS",
            "alac" to "Apple Lossless Audio Codec (ALAC)",
            "dexkit" to "org.luckypray:dexkit:",
            "flatbuffers" to "com.google.flatbuffers:flatbuffers-java:",
            "libcxx" to "dev.rikka.ndk.thirdparty:cxx:",
            "xposedkit" to "dev.ryuya.xposedkit:xposed-runtime-kit:",
            "kotlin" to "Kotlin standard library ",
        )

    // 見出し順が変わった場合は分割を中止し、元の文書を丸ごと参照できるようにする。
    fun split(text: String): Map<String, String> {
        val sections = linkedMapOf<String, String>()
        var start = 0
        var key = "project"
        for ((name, heading) in headings) {
            val boundary = text.indexOf("\n$heading", start)
            if (boundary < 0) return emptyMap()
            sections[key] = text.substring(start, boundary + 1)
            key = name
            start = boundary + 1
        }
        sections[key] = text.substring(start)
        return sections
    }

    fun apache(project: String): String {
        val heading =
            project.lineSequence().firstOrNull { it.trim() == "Apache License" } ?: return project
        return project.substring((project.indexOf(heading) - 1).coerceAtLeast(0)).trimEnd() + "\n"
    }

    fun coordinates(runtime: String) =
        runtime.lineSequence().map(String::trim).filter { it.matches(coordinate) }.toList()

    private val coordinate = Regex("[^: ]+:[^: ]+:[^: ]+")
}
