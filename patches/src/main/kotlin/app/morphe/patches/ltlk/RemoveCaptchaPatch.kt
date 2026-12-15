package app.morphe.patches.ltlk

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.bytecodePatch

@Suppress("unused")
val removeCaptchaPatch = bytecodePatch(
    name = "Remove captcha",
    description = "Removes the pattern captcha shown on the ending screen.",
    default = true,
) {
    compatibleWith(ltlkCompatibility)

    execute {
        // The ending screen only shows the captcha while he.j.C() (the pattern key the server
        // sent through he.j.X) is not empty. Always storing an empty key keeps it hidden.
        CaptchaPatternKeySetterFingerprint.method.addInstructions(
            0,
            """
                const-string p1, ""
            """,
        )
    }
}
