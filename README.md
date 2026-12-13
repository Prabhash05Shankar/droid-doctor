# droid-doctor

**Crash triage for Android, built for AI coding agents.**

droid-doctor is an [MCP](https://modelcontextprotocol.io) server (and a CLI) that gives Claude Code, Cursor and other agents what they need to fix Android crashes: it reads crashes from your device, **de-obfuscates R8 release traces with your `mapping.txt`**, groups duplicates, and shows the exact source line to fix.

[![CI](https://github.com/Prabhash05Shankar/droid-doctor/actions/workflows/ci.yml/badge.svg)](https://github.com/Prabhash05Shankar/droid-doctor/actions/workflows/ci.yml)
![Kotlin](https://img.shields.io/badge/Kotlin-2.4-7F52FF?logo=kotlin&logoColor=white)
![MCP](https://img.shields.io/badge/MCP-server-black)
![License: MIT](https://img.shields.io/badge/License-MIT-green.svg)
[![M8ven Score](https://m8ven.ai/badge/mcp/prabhash05shankar-droid-doctor-t8pezt?v=ca05750d2167e583e057f6586edd3b29)](https://m8ven.ai/mcp/prabhash05shankar-droid-doctor-t8pezt?s=readme)

<!-- TODO: demo GIF: "my app crashed, fix it" → get_crashes → agent edits the culprit line -->

```text
You:    The app crashes when I apply a coupon. Fix it.
Agent:  → get_crashes(package="com.example.shop", mapping_path=".../mapping.txt", project_root=".")
        2 occurrences of NullPointerException, culprit CheckoutViewModel.kt:27:
          > 27 |  val coupon = repository.find(normalized)!!
        find() returns null for unknown codes; I'll handle that case and show an error state.
```

## Why

Pasting a stack trace into an agent works until it doesn't:

- **Release crashes are obfuscated.** `at a.b.c.b(SourceFile:7)` means nothing to an agent. droid-doctor reads R8's `mapping.txt`, restores names and line numbers, and expands inlined frames.
- **Logcat is noisy.** Crashes are mixed in with thousands of lines from other processes. droid-doctor extracts Java/Kotlin crashes, ANRs and native (tombstone) crashes, including from a process that already died.
- **The same bug crashes many times.** Crashes are grouped by root cause and app frames, so the agent fixes one bug instead of reading 40 copies of it.
- **ANRs are a different problem.** Logcat only says *that* the app froze. droid-doctor reads the thread dumps, follows lock chains, and names the cause: a deadlock, a lock held during a network call, database or SharedPreferences work on the main thread, `runBlocking`, and more. It also spots the trap where the main thread was idle by the time the dump was taken.
- **The agent needs the code.** Each group points to the first frame in *your* code and shows those source lines.

It runs locally. No API key, no network calls, and nothing leaves your machine.

## Tools

| Tool | What it does |
|---|---|
| `get_crashes` | Reads recent crashes, ANRs and native crashes from the device, retraces, groups, and shows the culprit source. |
| `triage_stacktrace` | The same for text you already have: a pasted trace, a Crashlytics or Play Console export, a saved logcat. |
| `get_anrs` | Recent ANRs with their thread dumps, each with a diagnosis, the line to fix and how to fix it. Uses `/data/anr` or the dropbox, or a bug report on retail phones. |
| `analyze_anr` | The same for an ANR trace file, a dropbox dump or a `bugreport.zip` you already have. |
| `retrace_stacktrace` | De-obfuscates any text with a `mapping.txt` and keeps its format. |
| `read_logcat` | Recent logcat for one app, a minimum level, or lines containing some text. |
| `run_gradle_build` | Runs Gradle tasks and reports Kotlin/Java/AAPT errors with file, line and source context. |
| `analyze_build_log` | The same for a build log you already have. |
| `list_devices` | Connected devices and emulators. |

## Install

Requires **Java 17+**. The device tools need `adb`, which droid-doctor finds through `$ADB`, `$ANDROID_HOME` or your `PATH`.

1. Download `droid-doctor.jar` from [Releases](https://github.com/Prabhash05Shankar/droid-doctor/releases), or build it yourself:

   ```bash
   git clone https://github.com/Prabhash05Shankar/droid-doctor && cd droid-doctor
   ./gradlew shadowJar          # → build/libs/droid-doctor.jar
   ```

2. Add it to your agent.

   **Claude Code**

   ```bash
   claude mcp add droid-doctor -- java -jar /absolute/path/to/droid-doctor.jar
   ```

   **Cursor, Claude Desktop, Windsurf and other MCP clients**

   ```json
   {
     "mcpServers": {
       "droid-doctor": {
         "command": "java",
         "args": ["-jar", "/absolute/path/to/droid-doctor.jar"]
       }
     }
   }
   ```

3. Ask your agent things like:
   - *"The app just crashed on my phone. Find out why and fix it."*
   - *"Here's a Crashlytics trace from production. The mapping file is in app/build/outputs/mapping/release."*
   - *"The app froze when I tapped Apply. Find the ANR and fix it."*
   - *"Build the debug APK and fix whatever doesn't compile."*

## CLI

The same features work without an agent:

```bash
droid-doctor triage crash.txt --mapping app/build/outputs/mapping/release/mapping.txt --project .
adb logcat -d | droid-doctor triage
droid-doctor retrace obfuscated.txt --mapping mapping.txt
droid-doctor anr bugreport.zip --mapping mapping.txt --project .
droid-doctor build-log build-output.txt --project .
```

(`droid-doctor` here means `java -jar droid-doctor.jar`.)

## Try it in 30 seconds

The repo includes an obfuscated crash log from a small demo app, its R8 mapping, and its source:

```bash
./gradlew shadowJar
java -jar build/libs/droid-doctor.jar triage samples/crash-logcat.txt \
  --mapping samples/mapping.txt --project samples/demo-app
```

<details>
<summary>Output</summary>

````markdown
# droid-doctor triage

- **3** Java/Kotlin crash(es) in **2** group(s)
- **1** ANR(s)
- Retraced with mapping.txt: yes

## Group 1 of 2: `java.lang.NullPointerException` (2 occurrences)

- **Signature:** `c1962c83`
- **Root cause:** `java.lang.NullPointerException`
- **Culprit frame:** `com.example.shop.checkout.CheckoutViewModel.applyCoupon(CheckoutViewModel.kt:27)`
- **Seen:** process `com.example.shop`, thread `main`, first 12-10 14:03:22.115, last 12-10 14:09:13.377

**Source** `src/main/java/com/example/shop/checkout/CheckoutViewModel.kt:27`
```kotlin
  24 |         val normalized = repository.normalize(code)
  25 |         if (normalized.isEmpty()) return subtotal
  26 | 
> 27 |         val coupon = repository.find(normalized)!!
  28 |         val total = subtotal * (1 - coupon.percentOff / 100.0)
  29 |         state = CheckoutState(subtotal, total)
  30 |         return total
```

**Stack trace**
```
java.lang.NullPointerException
    at com.example.shop.checkout.CheckoutViewModel.applyCoupon(CheckoutViewModel.kt:27)
    at com.example.shop.checkout.CheckoutViewModel.onApplyClicked(CheckoutViewModel.kt:34)
    at com.example.shop.checkout.CheckoutFragment.onViewCreated$lambda$0(CheckoutFragment.kt:17)
    at android.view.View.performClick(View.java:7659)
    ...
```

## Group 2 of 2: `java.lang.IllegalArgumentException` (1 occurrence)

- **Root cause:** `java.lang.IllegalArgumentException: Coupon code must not be blank`
- **Culprit frame:** `com.example.shop.checkout.CouponRepository.normalize(CouponRepository.kt:11)`
...
````

The input was `at a.b.c.b(SourceFile:7)`. In group 2, one obfuscated frame expanded into two because R8 had inlined `normalize()` into `applyCoupon()`.

</details>

And an ANR, where the main thread waits for a lock that a background thread holds during a network call:

```bash
java -jar build/libs/droid-doctor.jar anr samples/anr-trace.txt \
  --mapping samples/mapping.txt --project samples/demo-app
```

<details>
<summary>Output</summary>

````markdown
## ANR 1 of 1: `com.example.shop` at 2026-12-10 14:12:02.441256118+0530

- **Reason:** Input dispatching timed out (... Waited 5001ms for MotionEvent ...)
- **Cause:** Main thread waiting for a lock
- **What happened:** The main thread (in `CouponRepository.find(CouponRepository.kt:17)`) is waiting for lock <0x0e2f1a10> (java.lang.Object) held by "coupon-sync" (tid 23, Native). That thread holds it while making a network call (`SocketInputStream.socketRead0(Native method)`), in `HttpCouponApi.fetchAll(HttpCouponApi.kt:14)`; the lock was taken in `CouponRepository.sync(CouponRepository.kt:26)`.
- **Fix here:** `com.example.shop.checkout.CouponRepository.sync(CouponRepository.kt:26)`
- **How to fix:** Don't hold a lock the main thread needs while doing slow work (network, disk, database), or stop sharing that lock with the main thread.

**Source** `src/main/java/com/example/shop/checkout/CouponRepository.kt:26`
```kotlin
  24 |     fun sync(api: CouponApi) {
  25 |         synchronized(lock) {
> 26 |             val fresh = api.fetchAll()
  27 |             cache.putAll(fresh)
  28 |         }
```
...
````

</details>

## How it works

```
logcat / pasted text
   │
   ├─ CrashExtractor ── FATAL EXCEPTION blocks, ANRs, native tombstones
   ├─ AnrAnalyzer ───── thread dumps, lock chains, deadlocks, main-thread I/O
   ├─ StackTraceParser ─ cause chains, "... N more", Crashlytics-style frames
   ├─ Retracer ──────── R8 mapping.txt: renames, line ranges, inline chains
   ├─ Triage ────────── groups by root cause + top app frames, picks the culprit
   └─ SourceLocator ─── finds the .kt/.java file and returns the lines around it
```

Built with Kotlin and the official [MCP Kotlin SDK](https://github.com/modelcontextprotocol/kotlin-sdk).

## Roadmap

- [x] ANR thread dumps and cause analysis (`/data/anr`, dropbox, `adb bugreport`)
- [ ] Native crash symbolication with `ndk-stack` and unstripped `.so` files
- [ ] Crashlytics BigQuery export as a crash source
- [ ] Screenshot + UI hierarchy at crash time
- [ ] One-line install (Homebrew, Scoop, `npx` wrapper)

Ideas and PRs welcome. See [CONTRIBUTING.md](CONTRIBUTING.md).

## License

[MIT](LICENSE)
