package com.doorking.gate.feature.admin

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Architecture guard: only the designated resource owners may call direct PUT methods
 * (`api.updatePrefs`, `api.saveSettings`, `api.updateGateLogin`).
 */
class NoDirectWriteCallsTest {
    private val allowedOwners = mapOf(
        "updatePrefs" to setOf("VersionedResource.kt"),
        "saveSettings" to setOf("VersionedResource.kt"),
        "updateGateLogin" to setOf("VersionedResource.kt")
    )

    @Test
    fun noDirectResourcePutOutsideDesignatedOwners() {
        val mainDir = File("src/main/kotlin")
        assertTrue("Expected src/main/kotlin at ${mainDir.absolutePath}", mainDir.isDirectory)
        val violations = mutableListOf<String>()
        val callPattern = Regex("""\bapi\.(updatePrefs|saveSettings|updateGateLogin)\s*\(""")

        mainDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                file.readLines().forEachIndexed { idx, line ->
                    callPattern.findAll(line).forEach { match ->
                        val method = match.groupValues[1]
                        val allowed = allowedOwners[method].orEmpty()
                        if (file.name !in allowed) {
                            violations += "${file.path}:${idx + 1} calls api.$method()"
                        }
                    }
                }
            }

        assertTrue(
            "Direct PUT calls outside resource owners:\n${violations.joinToString("\n")}",
            violations.isEmpty()
        )
    }

    @Test
    fun noDirectOwnerCurrentRevisionReadsOutsideVersionedResource() {
        val mainDir = File("src/main/kotlin")
        assertTrue("Expected src/main/kotlin at ${mainDir.absolutePath}", mainDir.isDirectory)
        val violations = mutableListOf<String>()
        val revPattern =
            Regex("""\b(login|prefs|settings|loginOwner|prefsOwner|settingsOwner)\.state\.value\.revision\b""")

        mainDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name != "VersionedResource.kt" }
            .forEach { file ->
                file.readLines().forEachIndexed { idx, line ->
                    if (revPattern.containsMatchIn(line)) {
                        violations += "${file.path}:${idx + 1}: ${line.trim()}"
                    }
                }
            }

        assertTrue(
            "Direct owner current revision reads outside VersionedResource.kt:\n${violations.joinToString("\n")}",
            violations.isEmpty()
        )
    }

    /**
     * A revision read from delegated Compose state is read when the callback runs, while the values in
     * the same request come from the last composition. A save could then carry old values with a new revision.
     */
    @Test
    fun revisionIsNeverReadFromDelegatedComposeState() {
        val mainDir = File("src/main/kotlin")
        assertTrue("Expected src/main/kotlin at ${mainDir.absolutePath}", mainDir.isDirectory)
        val delegated = Regex("""val\s+(\w+)\s+by\s+[\w.]+\.collectAsState(?:WithLifecycle)?\(""")
        val violations = mainDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { file ->
                val text = file.readText()
                delegated.findAll(text).map { it.groupValues[1] }.distinct()
                    .filter { name ->
                        Regex("""\b$name\??\.(?:revision|(?:settings|prefs|login)Revision)\b""").containsMatchIn(text)
                    }
                    .map { name -> "${file.path} reads the revision from delegated state $name" }
            }
            .toList()

        assertTrue(
            "Take values and revision from one image per composition:\n${violations.joinToString("\n")}",
            violations.isEmpty()
        )
    }

    @Test
    fun noDirectAssignedRegisterBridgeOutsideVersionedResource() {
        val mainDir = File("src/main/kotlin")
        assertTrue("Expected src/main/kotlin at ${mainDir.absolutePath}", mainDir.isDirectory)
        val violations = mutableListOf<String>()

        mainDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name != "VersionedResource.kt" }
            .forEach { file ->
                val text = file.readText()
                var idx = text.indexOf("api.registerBridge(")
                while (idx >= 0) {
                    val end = (idx + 400).coerceAtMost(text.length)
                    val window = text.substring(idx, end)
                    if (Regex("""assign\s*=\s*true\b""").containsMatchIn(window)) {
                        val line = text.substring(0, idx).count { it == '\n' } + 1
                        violations += "${file.path}:$line calls api.registerBridge(assign = true)"
                    }
                    idx = text.indexOf("api.registerBridge(", idx + 1)
                }
            }

        assertTrue(
            "Direct assigned registerBridge calls outside VersionedResource.kt:\n${violations.joinToString("\n")}",
            violations.isEmpty()
        )
    }
}
