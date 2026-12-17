# Java on PocketHost

Android has no standalone Java runtime (`/apex/com.android.art/bin/java` is ART, not a JVM),
so PocketHost brings its own Android (Bionic) builds of OpenJDK. Nothing has to be installed
by hand — not Termux, not a JDK.

## What is downloaded, and when

| Runtime | Used for | Where it comes from | Size | Check | Installed to |
|---|---|---|---|---|---|
| JRE 17 | Minecraft ≤ 1.20.4 | PojavLauncher `jre17-multiarch` release | ~40 MB | exact byte size pinned per ABI | `tools/jre/` |
| JRE 21 | Minecraft 1.20.5+ | AngelAuraMC `angelauramc-openjdk-build`, release `download_jre21` | ~29 MB | exact size **and SHA-256** pinned per ABI | `tools/jre21/` |

Both download on the first **Start** of a server that needs them (resumable, 3 attempts),
are checked, then extracted. A download that fails the check is deleted and never run.
The pinned values live in `EmbeddedJava.expectedJreSize()` and `EmbeddedJava.jre21Asset()`.

The right runtime is chosen by game version (`EmbeddedJava.minJavaForMinecraft`).

## Using your own JRE

You can still drop a JRE in by hand through **Files**: unpack it so that
`tools/jre21/bin/java` (or `tools/jre/bin/java`) exists. PocketHost uses it as is and does
not overwrite it. It must be an **Android/Bionic** build — desktop Linux (glibc) JREs do not
run on Android.

## How a server is run

1. **In-process (default):** the JRE's `libjvm.so` is loaded into a separate app process
   (`:jvm`) and the server jar runs there. This avoids Android's W^X exec ban.
2. **Exec fallback:** `java` is started through `/system/bin/linker64` with
   `LD_LIBRARY_PATH` pointing into the JRE.

## Troubleshooting

- *"Java 21 not found … the auto-download above failed"* — check the network and press
  Start again; the download resumes.
- *"archive check failed"* — the file on the server changed or the download was corrupted.
  It was deleted; Start downloads it again. If it keeps failing, the upstream asset was
  replaced and the pinned hash in `EmbeddedJava` must be updated.
- 32-bit devices: Minecraft needs a lot of RAM; prefer 1.20.4 or older with ≤ 1 GB heap.
