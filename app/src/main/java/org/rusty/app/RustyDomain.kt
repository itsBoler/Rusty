package org.rusty.app

import android.content.Context
import java.io.File
import org.rusty.app.projects.ProjectBusyRegistry
import org.rusty.app.projects.ProjectManager

/** One app-scoped project domain shared by Compose UI and the MCP service. */
class RustyDomain(context: Context) {
    val projects = ProjectManager(File(context.filesDir, "projects"))
    val busy = ProjectBusyRegistry()
}
