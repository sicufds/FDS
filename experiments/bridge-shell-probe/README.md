# B2.0 — FDS-owned Shell identity probe

Only disposable Android emulator CI, no production or personal device use. This experiment is independent of Shizuku, Root, and the compute sandbox. The CI-owned ADB connection must already be authorized; this is not an embedded ADB launcher or a wireless pairing implementation.

`probe.c` accepts only UID 2000 (not root) and an explicitly validated synthetic host app UID in the primary emulator user. A one-use abstract Unix socket uses kernel peer credentials; the app validates the server's shell UID before exchanging the fixed eight-byte HELLO/STOP messages. No arbitrary commands, privileged data, device targets, broker, network listener, or background restart. The probe exits on stop, admitted connection failure, bounded attempts or 90-second deadline. CI verifies actual Android instrumentation success and process exit. The random endpoint is not a credential; shell UID alone is not production service authentication.

Run manually via `bridge-shell-probe.yml`. Do not change SELinux, use root, or bypass denial if the socket fails. An emulator result is feasibility evidence only; subsequent work needs trustworthy service build identity, mutual session authentication, user-driven system pairing, explicit stop/revoke, true ARM64/OEM tests and existing Core admission before any actual operation. Claude owns the pairing UI.
