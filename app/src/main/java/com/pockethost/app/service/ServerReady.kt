package com.pockethost.app.service

/** Recognises the moment a Minecraft server can take players. */
object ServerReady {
    // Vanilla, Paper, Purpur, Fabric, Forge: `Done (12.3s)! For help, type "help"`.
    private val DONE = Regex("""Done \([^)]*\)! For help""")

    /** True when [log] (this boot's part only) has the "Done" line. */
    fun isDone(log: String): Boolean = DONE.containsMatchIn(log)
}
