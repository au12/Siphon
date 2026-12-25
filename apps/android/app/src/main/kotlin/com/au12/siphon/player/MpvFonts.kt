package com.au12.siphon.player

import android.content.Context
import java.io.File

/** Fonts for mpv's subtitles on Android, where libass finds none by itself. */
object MpvFonts {
    fun configDir(context: Context): File {
        val dir = File(context.filesDir, "mpv").apply { mkdirs() }
        val conf = File(dir, "fonts.conf")
        if (!conf.exists()) {
            val cache = File(context.cacheDir, "fontconfig").apply { mkdirs() }
            runCatching {
                conf.writeText("""
                    <?xml version="1.0"?>
                    <fontconfig>
                        <dir>/system/fonts</dir>
                        <dir>/product/fonts</dir>
                        <cachedir>${cache.path}</cachedir>
                        <alias><family>sans-serif</family><prefer><family>Roboto</family><family>Noto Sans</family></prefer></alias>
                        <alias><family>serif</family><prefer><family>Noto Serif</family></prefer></alias>
                        <alias><family>monospace</family><prefer><family>Droid Sans Mono</family><family>Cutive Mono</family></prefer></alias>
                    </fontconfig>
                """.trimIndent())
            }
        }
        // Without fontconfig, mpv uses subfont.ttf from its config folder as the font for everything.
        val fallback = File(dir, "subfont.ttf")
        if (!fallback.exists() || fallback.length() == 0L) {
            listOf("Roboto-Regular.ttf", "RobotoStatic-Regular.ttf", "NotoSans-Regular.ttf", "DroidSans.ttf")
                .map { File("/system/fonts", it) }.firstOrNull { it.exists() }
                ?.let { runCatching { it.copyTo(fallback, overwrite = true) } }
        }
        return dir
    }
}
