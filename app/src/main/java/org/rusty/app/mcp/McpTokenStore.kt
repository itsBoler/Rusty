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
        writeSecure(file, token)
        return token
    }

    /** M6 token rotation: atomically replace the token with a fresh 256-bit value. */
    @Synchronized
    fun rotate(context: Context): String {
        val token = McpAuth.newToken()
        writeSecure(tokenFile(context), token)
        return token
    }

    private fun writeSecure(file: File, token: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "token.tmp")
        runCatching {
            tmp.writeText(token)
            applyPrivatePerms(tmp)
            if (!tmp.renameTo(file)) {
                file.writeText(token)
                tmp.delete()
            }
            applyPrivatePerms(file)
        }.onFailure {
            runCatching { tmp.delete() }
            file.writeText(token)
            applyPrivatePerms(file)
        }
    }

    private fun applyPrivatePerms(file: File) {
        runCatching {
            file.setReadable(false, false)
            file.setWritable(false, false)
            file.setExecutable(false, false)
            file.setReadable(true, true)
            file.setWritable(true, true)
        }
    }
}
