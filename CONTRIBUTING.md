# Contributing to droid-doctor

Thanks for helping. Bug reports with a real (anonymised) crash log or mapping snippet are the most useful contribution of all.

## Build and test

```bash
./gradlew build          # compile + tests
./gradlew shadowJar      # build/libs/droid-doctor.jar
```

Java 17+ is required. The tests use the files in `samples/`, so run Gradle from the repo root.

## Project layout

| Package | Responsibility |
|---|---|
| `logcat` | Parsing `adb logcat -v threadtime` lines |
| `crash` | Stack trace parsing, crash extraction, grouping (`Triage`) |
| `retrace` | R8/ProGuard `mapping.txt` parsing and retracing |
| `source` | Finding source files and lines for a frame |
| `gradle` | Running Gradle and parsing build logs |
| `adb` | Talking to devices |
| `report` | Markdown output |
| `mcp` | The MCP server and its tool definitions |

## Guidelines

- Every parser change comes with a test that uses real-looking input.
- Tool output is read by AI agents: keep it short, structured and free of noise.
- stdout belongs to the MCP protocol. Never print to it in server code; use stderr.
- Anything passed to `adb shell` or Gradle is validated first. Keep it that way.

## Good first issues

Look for the [`good first issue`](https://github.com/Prabhash05Shankar/droid-doctor/labels/good%20first%20issue) label, or pick something from the README roadmap and open an issue to discuss it first.
