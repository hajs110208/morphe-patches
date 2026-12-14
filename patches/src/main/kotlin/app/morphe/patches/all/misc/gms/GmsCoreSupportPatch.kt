/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * Original hard forked code:
 * https://github.com/ReVanced/revanced-patches/commit/724e6d61b2ecd868c1a9a37d465a688e83a74799
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to Morphe contributions.
 */

package app.morphe.patches.all.misc.gms

import app.morphe.patcher.PackageMetadata
import app.morphe.patcher.apk.ApkSignatureScheme
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.Option
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
import app.morphe.patcher.patch.stringOption
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import org.w3c.dom.Element
import java.security.MessageDigest

/**
 * Vendor id of MicroG-RE.
 */
private const val VENDOR = "app.revanced"
private const val GMS_CORE_PACKAGE_NAME = "$VENDOR.android.gms"
private const val AUTO = "Auto"

/**
 * MicroG-RE and the other MicroG variants the app may need to see.
 */
private val MICROG_PACKAGE_NAMES = listOf(
    GMS_CORE_PACKAGE_NAME,
    "com.mgoogle.android.gms",
    "org.microg.gms",
)

private val SHA1_REGEX = Regex("^[0-9a-f]{40}$")

private fun String.toVendor() = replaceFirst("com.google", VENDOR)

private val stringReplacements: Map<String, String> = buildMap {
    put("com.google", VENDOR)
    put("com.google.android.gms", GMS_CORE_PACKAGE_NAME)

    with(GmsCoreConstants) {
        (PERMISSIONS + ACTIONS + AUTHORITIES).forEach { put(it, it.toVendor()) }
    }
}

private val contentUriReplacements =
    GmsCoreConstants.AUTHORITIES.map { "content://$it" to "content://${it.toVendor()}" }

private fun replacementFor(string: String): String? {
    stringReplacements[string]?.let { return it }

    if (!string.startsWith("content://")) return null

    return contentUriReplacements
        .firstOrNull { (from, _) -> string == from || string.startsWith("$from/") }
        ?.let { (from, to) -> to + string.removePrefix(from) }
}

private fun Method.hasReplaceableString() = implementation?.instructions?.any {
    val string = ((it as? ReferenceInstruction)?.reference as? StringReference)?.string
    string != null && replacementFor(string) != null
} == true

/**
 * @return The SHA-1 of the certificate the original app is signed with, as lower case hex.
 */
private fun PackageMetadata.originalSignature(): String {
    // V2 comes first, because it holds the original certificate if the signing key was rotated.
    val certificate = listOf(ApkSignatureScheme.V2, ApkSignatureScheme.V3, ApkSignatureScheme.V31)
        .firstNotNullOfOrNull { signingCertificates[it]?.firstOrNull() }
        ?: throw PatchException(
            "Could not read the signature of the app. Set the \"Original signature\" option " +
                    "to the SHA-1 of the certificate of the original app."
        )

    return MessageDigest.getInstance("SHA-1")
        .digest(certificate.encoded)
        .joinToString("") { "%02x".format(it) }
}

// Set by the public patch, so the option is shown to the user.
private lateinit var signatureOption: Option<String>

private val gmsCoreManifestPatch = resourcePatch {
    execute {
        val packageName = packageMetadata.packageName
        val signature = signatureOption.value!!.let {
            if (it == AUTO) packageMetadata.originalSignature() else it.replace(":", "").lowercase()
        }

        document("AndroidManifest.xml").use { document ->
            val manifest = document.documentElement
            val application = document.getElementsByTagName("application").item(0) as? Element
                ?: throw PatchException("<application> not found in AndroidManifest.xml")

            // Rename the GMS permissions, actions and authorities that the app declares it uses.
            val elements = document.getElementsByTagName("*")
            for (i in 0 until elements.length) {
                val element = elements.item(i) as Element
                val attributes = element.attributes

                for (j in 0 until attributes.length) {
                    val attribute = attributes.item(j)
                    val value = attribute.nodeValue
                    attribute.nodeValue = if (value.startsWith("com.google.android.c2dm")) {
                        value.toVendor()
                    } else if (attribute.nodeName == "android:authorities" && element.tagName == "provider" &&
                        (element.parentNode as? Element)?.tagName == "queries"
                    ) {
                        // Providers the app looks up, not the ones it declares itself.
                        value.split(";").joinToString(";") {
                            if (it in GmsCoreConstants.AUTHORITIES) it.toVendor() else it
                        }
                    } else if (attribute.nodeName == "android:name") {
                        // Only exact matches, so meta-data such as com.google.android.gms.version is kept.
                        stringReplacements[value].takeIf { element.tagName != "meta-data" } ?: value
                    } else {
                        value
                    }
                }
            }

            // GmsCore reads this to act as if the request came from the original app.
            mapOf(
                "$GMS_CORE_PACKAGE_NAME.SPOOFED_PACKAGE_NAME" to packageName,
                "$GMS_CORE_PACKAGE_NAME.SPOOFED_PACKAGE_SIGNATURE" to signature,
                "$VENDOR.MICROG_PACKAGE_NAME" to GMS_CORE_PACKAGE_NAME,
            ).forEach { (name, value) ->
                application.appendChild(
                    document.createElement("meta-data").apply {
                        setAttribute("android:name", name)
                        setAttribute("android:value", value)
                    }
                )
            }

            // Make GmsCore visible to the app on Android 11 and newer.
            val queries = (0 until manifest.childNodes.length)
                .mapNotNull { manifest.childNodes.item(it) as? Element }
                .firstOrNull { it.tagName == "queries" }
                ?: document.createElement("queries").also { manifest.appendChild(it) }

            val visiblePackages = (0 until queries.childNodes.length)
                .mapNotNull { queries.childNodes.item(it) as? Element }
                .filter { it.tagName == "package" }
                .map { it.getAttribute("android:name") }
                .toSet()

            (MICROG_PACKAGE_NAMES - visiblePackages).forEach { microG ->
                queries.appendChild(
                    document.createElement("package").apply {
                        setAttribute("android:name", microG)
                    }
                )
            }
        }
    }
}

@Suppress("unused")
val gmsCoreSupportPatch = bytecodePatch(
    name = "GmsCore support",
    description = "Allows the app to use MicroG-RE instead of Google Play Services, so Google " +
            "services can keep working with the re-signed app. Requires MicroG-RE to be installed. " +
            "Does not work with all apps.",
    default = false,
) {
    signatureOption = stringOption(
        key = "originalSignature",
        default = AUTO,
        values = mapOf(AUTO to AUTO),
        title = "Original signature",
        description = "SHA-1 of the certificate of the original app. By default it is read from " +
                "the patched APK. Set it if the APK was already modified or re-signed.",
        required = true,
    ) {
        it == AUTO || it!!.replace(":", "").lowercase().matches(SHA1_REGEX)
    }

    dependsOn(gmsCoreManifestPatch)

    execute {
        // Skip the Play Services availability checks. Both are missing from apps that obfuscate
        // or do not include them.
        GooglePlayUtilityFingerprint.methodOrNull?.addInstructions(
            0,
            """
                const/4 v0, 0x0
                return v0
            """,
        )
        ServiceCheckFingerprint.methodOrNull?.addInstructions(0, "return-void")

        // Collect first, because classes cannot be made mutable while iterating over them.
        val classTypes = mutableListOf<String>()
        classDefForEach { classDef ->
            if (!classDef.type.startsWith("Lapp/morphe/") && classDef.methods.any { it.hasReplaceableString() }) {
                classTypes.add(classDef.type)
            }
        }

        if (classTypes.isEmpty()) {
            throw PatchException("The app does not appear to use Google Play Services")
        }

        classTypes.forEach { type ->
            mutableClassDefBy(type).methods.forEach { method ->
                val instructions = method.implementation?.instructions?.toList() ?: return@forEach

                instructions.forEachIndexed instruction@{ index, instruction ->
                    val string = ((instruction as? ReferenceInstruction)?.reference as? StringReference)?.string
                        ?: return@instruction
                    val replacement = replacementFor(string) ?: return@instruction
                    val register = (instruction as OneRegisterInstruction).registerA

                    method.replaceInstruction(index, "const-string v$register, \"$replacement\"")
                }
            }
        }
    }
}
