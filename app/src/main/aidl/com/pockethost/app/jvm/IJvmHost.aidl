package com.pockethost.app.jvm;

/**
 * Minecraft JVM host running in the separate ":jvm" process (JvmHostService).
 * Mirrors InProcessServer; called by JvmHostClient in the main process.
 * String ids may be null ("any server").
 */
interface IJvmHost {
    int pid();

    /** Returns InProcessServer.StartResult.ordinal(). */
    int start(String id, String jarPath, String workDir, int maxMemoryMB, int minMemoryMB,
              in List<String> userArgs, String minecraftVersion, int serverPort, String javaPath);

    boolean isRunning(String id);
    String serverId();
    boolean sendInput(String id, String data);
    boolean sendRaw(String id, in byte[] bytes);
    boolean stop(String id, String workDir);
    boolean requestStop(String id);
    boolean awaitStop(long timeoutMs);
    /** True once the world is written to disk after a stop (see InProcessServer.awaitSaved). */
    boolean awaitSaved(long timeoutMs);
    boolean isWorkerAlive();
    String describeFacts();
    String lastError();
}
