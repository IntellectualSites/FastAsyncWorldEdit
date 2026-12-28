import groovy.json.JsonSlurper

tasks.register("syncTranslations") {
    group = "translations"
    description = "Updates the keys in all translations to match the English strings.json."
    val root = rootDir
    doLast {
        val englishPath = "worldedit-core/src/main/resources/lang/strings.json"

        fun git(vararg args: String): String? {
            val process = ProcessBuilder("git", *args).directory(root)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start()
            val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
            return output.takeIf { process.waitFor() == 0 }
        }

        fun parse(json: String) = (JsonSlurper().parseText(json) as Map<*, *>)
                .entries.associate { it.key as String to it.value as String }

        fun quote(text: String) = text.map {
            when {
                it == '"' || it == '\\' -> "\\$it"
                it == '\n' -> "\\n"
                it < ' ' -> "\\u%04x".format(it.code)
                else -> it.toString()
            }
        }.joinToString("", "\"", "\"")

        // The state before the current changes, used to find English messages that were changed
        val base = git("merge-base", "HEAD", "origin/main")?.trim() ?: "HEAD"
        fun before(revision: String, path: String) = git("show", "$revision:$path")?.let(::parse).orEmpty()

        val english = parse(root.resolve(englishPath).readText())
        val englishBefore = listOf(base, "HEAD").map { it to before(it, englishPath) }

        root.resolve("translations").listFiles { file -> file.isDirectory }!!.sorted().forEach { directory ->
            val file = directory.resolve("strings.json")
            val old = parse(file.readText())
            val oldBefore = englishBefore.associate { (revision, _) ->
                revision to before(revision, "translations/${directory.name}/strings.json")
            }
            val reset = english.keys.filter { key ->
                key in old && old[key] != english[key] && englishBefore.any { (revision, messages) ->
                    // Keep translations that were updated together with the English message
                    key in messages && messages[key] != english[key] && oldBefore.getValue(revision)[key] == old[key]
                }
            }
            val new = english.mapValues { (key, message) -> if (key in reset) message else old[key] ?: message }
            file.writeText(new.entries.joinToString(",\n", "{\n", "\n}\n") { "  ${quote(it.key)}: ${quote(it.value)}" })

            val untranslated = english.keys.filter { new[it] == english[it] }
            logger.lifecycle("${directory.name}: ${(english.keys - old.keys).size} added, ${(old.keys - english.keys).size} removed, " +
                    "${reset.size} reset, ${untranslated.size} same as English")
            reset.forEach { logger.lifecycle("  reset, the English message changed: $it") }
            untranslated.forEach { logger.info("  same as English: $it") }
        }
    }
}
