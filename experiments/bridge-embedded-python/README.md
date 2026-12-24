# Bridge S2.1 native Python runtime feasibility

This experiment is not an Android service, agent tool, or production dependency. It builds upstream MicroPython v1.26.1 at exactly 647c8b96cae7e202c7a020395b7cfe65e5b8ce04 (the official tag resolves to this commit; the tag is unsigned). No vendored binary or runtime download. The official embed port is generated from verified Git object identity; no submodule or third-party installer.

Run bash build.sh for host tests, or bash build.sh --android with Android NDK 27.2.12479018 installed for both Android API 30 native link tests. The build downloads source exclusively from the official repository. Output stays in a disposable build directory. No APK or public artifact. The upstream MIT license remains in the checked-out source; if a later phase redistributes the compiled library, it must package the upstream notice/license with it.

The custom minimal port disables external imports, file open, and persistent code loading; no OS/network modules or Java bridge are registered. Tests require fixed heap exhaustion to return MemoryError, output to be bounded, exceptions not to leak partial output, arithmetic to work and no-file/no-network probes to be rejected. The 2 MiB fixed GC heap is not a process-wide RSS bound. Native code must still execute exclusively in the isolated Android process with an independent watchdog and exact Binder death confirmation before user code is admitted.

S2.2: only after successful native compile + smoke results, add JNI carrier in S1 isolated service with a separate opt-in test profile, test under real Android before installing any companion, and test ARM64. Existing Lua path stays intact. No production change until signed-off device results.
