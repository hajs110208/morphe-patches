package app.morphe.patches.ltlk

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch

/**
 * The manifest <queries> block (auto clicker / macro apps, launcher and browser intents, ...)
 * gives the app package visibility on Android 11+. Without it getPackageInfo() for those
 * packages throws NameNotFoundException, so they can no longer be detected.
 * The modified apk shipped without this block as well.
 */
private val removeQueriesPatch = resourcePatch {
    execute {
        document("AndroidManifest.xml").use { doc ->
            val queries = doc.documentElement.getElementsByTagName("queries")
            while (queries.length > 0) {
                val node = queries.item(0)
                node.parentNode.removeChild(node)
            }
        }
    }
}

@Suppress("unused")
val removePackageDetectionPatch = bytecodePatch(
    name = "Remove package detection",
    description = "Stops the app from detecting installed auto clicker / macro apps.",
    default = true,
) {
    compatibleWith(ltlkCompatibility)
    dependsOn(removeQueriesPatch)

    execute {
        AutoClickerInstalledFingerprint.method.addInstructions(
            0,
            """
                const/4 v0, 0x0
                return v0
            """,
        )
    }
}
