# Java versions in xIDE — feasibility notes

Written with the 9.08 release (Dec 21, 2026). This is a design/feasibility
note, not a shipped feature: 9.08 keeps the current JDK and fixes dependency
downloads around it. Functionality first, no redesign.

## Where we are now (9.08)

- On-device toolchain: AndroidIDE-ported **JDK 11**, Gradle 7.6.4,
  build-tools 34.0.4, android-33. User-project template: AGP 7.4.2,
  Kotlin 1.8.22, compileSdk 33.
- That JDK 11's TLS stack is rejected by Maven Central
  (`Received fatal alert: handshake_failure`). Android's own TLS works fine,
  which is why Download SDK always succeeded while Gradle dependency
  downloads failed.
- **9.08 fix:** a localhost Maven proxy inside xIDE
  (`compile/MavenProxy.kt`). Gradle talks plain HTTP to `127.0.0.1` on an
  ephemeral port during an assemble; xIDE fetches upstream over verified
  HTTPS, streams it back, and disk-caches it (`filesDir/maven-cache`).
  A generated Gradle init script rewrites pluginManagement,
  dependencyResolutionManagement, buildscript, and project repositories to
  the proxy — known repos (Maven Central, Google, Gradle Plugin Portal)
  by name, any other https repo through a generic `/repo/<host>/...` route.
  `allowInsecureProtocol` is set only on loopback-rewritten repositories,
  and `FAIL_ON_PROJECT_REPOS` is preserved.
- Important consequence: **networking is now decoupled from the JDK.**
  The proxy keeps working across a future JDK swap and can simply be
  switched off once a JDK with a healthy TLS stack lands. That removes the
  urgency from the JDK migration — it becomes a toolchain-modernization
  project, not a blocker fix.

## Can xIDE offer multiple Java versions? Yes — design

Selectable toolchains are feasible without redesigning the app. Sketch:

1. **Toolchain registry (manifest-driven).** A small JSON manifest per
   toolchain: `id` (`jdk11`, `jdk17`, later `jdk21`), display name, Java
   version, download URLs + checksums + sizes, matching Gradle version,
   and the template stack it pairs with (AGP/Kotlin/compileSdk). The
   installer downloads into side-by-side directories
   (`toolchain/jdk-11/`, `toolchain/jdk-17/`, `toolchain/gradle-7.6.4/`,
   `toolchain/gradle-8.x/`) instead of today's single `toolchain/jdk`.
2. **Probe, don't assume.** `Toolchain.probe` already discovers java and
   the Gradle launcher by walking the tree. Extend it to probe each
   installed toolchain and parse `java -version` output, so the UI shows
   what is actually on the phone, not what a settings flag claims.
3. **Per-project selection.** Store `toolchainId` on the project (default:
   newest installed that the template supports). Assemble resolves
   java/Gradle from that project's toolchain. A global default in Settings
   covers new projects. Old projects keep building on JDK 11 after 17
   arrives — no forced migration.
4. **Compatibility matrix is the real constraint.** JDK, Gradle, AGP, and
   Kotlin move together:
   - JDK 11 → Gradle 7.6.4 → AGP 7.4.2 → Kotlin 1.8.22 → compileSdk 33
     (today's template).
   - JDK 17 → Gradle 8.x → AGP 8.x → Kotlin 2.x → compileSdk 34/35.
   Templates should be versioned with the toolchain, so creating a project
   picks a coherent stack. Mixing (AGP 8 on JDK 11, Kotlin 2.x on
   Gradle 7.6) fails in confusing ways; the registry should refuse
   incoherent combinations up front with a plain-English message.
5. **Proxy as a per-toolchain toggle.** JDK 11: proxy on (required).
   JDK 17+: proxy optional — keep it available as a cache/offline aid and
   as a fallback if a future upstream TLS change breaks the bundled JDK
   again. Default off only after on-device proof that direct HTTPS works.
6. **Disk honesty.** Each JDK is hundreds of MB unpacked; the full
   toolchain is ~3 GB today. Settings must show per-toolchain size and
   offer delete, and the installer should verify checksums and support
   resume before we ask anyone to download a second JDK. (Both are known
   gaps in the current installer.)

## The JDK 17 phase (separate, larger change)

AndroidIDE deprecated the ported JDK 11 in favor of JDK 17, but their
current JDK 17/21 route is **Termux-packaged OpenJDK** — there is no
standalone tarball to drop in. Adopting it means:

- Extracting `.deb` dependency trees (OpenJDK plus its library deps) and
  relocating them from the Termux prefix
  (`/data/data/com.termux/files/usr`) into xIDE's app storage. Termux
  packages hardcode that prefix in places (rpaths, config, helper
  scripts), so this needs path rewriting and/or `LD_LIBRARY_PATH`
  discipline, and it must keep working with xIDE's linker64 + LD_PRELOAD
  exec shim and heap-pointer-tagging workaround.
- Re-validating the whole exec path (java, javac, aapt2, Kotlin daemon)
  on ARM64, plus memory: newer JDKs + Gradle 8 + Kotlin 2.x want more
  heap than the current `-Xmx768m` budget on low-RAM phones.
- Bumping the user template in lockstep (Gradle 8.x / AGP 8.x /
  Kotlin 2.x / compileSdk 34+) and re-testing a clean assemble end to end.
- Alternatives worth a spike before committing: any maintained
  Android-targeted OpenJDK 17 tarball (AndroidIDE-adjacent projects),
  building OpenJDK for Android/bionic ourselves (large, ongoing), or
  shipping a glibc compatibility layer for stock aarch64 Linux JDKs
  (heavy, fragile). BouncyCastle/BCJSSE injection into JDK 11 was
  considered and rejected in 9.08: ~8–10 MB of jars, agent injection into
  every Gradle/Kotlin process, and it still leaves an EOL stack. The
  proxy solves the same problem with no new crypto.

Effort read: selectable-toolchain plumbing (registry, probe, per-project
setting, template versioning) is a contained, medium change. The JDK 17
extraction itself is the risky part — budget it as its own phase with a
device test matrix, not as a rider on another release.

## Suggested order

1. **9.08 (done):** Maven proxy + copyable log + running status. JDK 11
   builds can download dependencies again.
2. Installer hardening: checksums, resume, repair/re-download, per-part
   sizes. Needed before multi-GB multi-toolchain downloads are sane.
3. Toolchain registry + side-by-side installs + per-project selection,
   still shipping only JDK 11 — proves the plumbing with a known-good JDK.
4. JDK 17 spike: Termux `.deb` extraction in a branch, exec-shim proof,
   `java -version` + aapt2 + a hello-world assemble on a real phone.
5. Template bump (Gradle 8.x / AGP 8.x / Kotlin 2.x) gated on step 4,
   proxy default-off for JDK 17 after direct-TLS proof.
6. JDK 21 only if a template/AGP combination actually needs it; each
   extra JDK is disk, download time, and test surface.
