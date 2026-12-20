package org.rusty.app.mcp

import android.content.Context
import java.io.File

/** App-private token storage (`filesDir/rusty/mcp/token`, mode 600). */
object McpTokenStore {
    fun tokenFile(context: Context): File = File(context.filesDir, "rusty/mcp/token")

    @Synchronized
    fun getOrCreate(context: Context): String {
        val file = tokenFile(context)
        if (file.isFile) {
            val existing = runCatching { file.readText().trim() }.getOrDefault("")
            if (existing.isNotEmpty()) return existing
        }
        val token = McpAuth.newToken()
        file.parentFile?.mkdirs()
        file.writeText(token)
        runCatching {
            file.setReadable(false, false)
            file.setWritable(false, false)
            file.setExecutable(false, false)
            file.setReadable(true, true)
            file.setWritable(true, true)
        }
        return token
    }
}
