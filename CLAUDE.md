# Vidzy: working notes for Claude

- **Before every reply, check: the whole reply is in Hebrew.** The user asked for this rule
  (2026-12-16) after receiving a reply in English. This includes summaries, tables and questions;
  only links, code, file names and model names may stay in English.
- Talk to the user in Hebrew only, simple and clear: they don't read English (links and code are the only exception). UI strings are Hebrew, RTL.
- Read docs/KNOWLEDGE.md (lessons from Sculpzy) before changing the engine, memory handling, heat, logging or tests.
- Licenses: the user decided (2026-12-16) to build all four researched models (Neodragon, MobileWan, Wan 2.2 5B, Wan 2.1 1.3B) first and check licenses later. Before any public release, every part (code, weights, text encoder, VAE, upscaler) needs a license check with evidence in docs/legal-evidence/.
- Every pushed build gets a release tag apk-N from CI; after a push, wait for CI and give the user the direct link.
- Git: local commits only. **Never push without the user's explicit approval.** Branch `claude/loving-gates-skffk9`.
- Look: Sculpzy's design language in black and white only. No color anywhere; errors are shown with
  inverted (white) chips and icons. All components are in `ui/Theme.kt`; reuse them.
- Never claim something works on the phone without a real run. State what was tested and how.
- Every long step runs inside `Run.stage(...)`, so it shows up in reports and the benchmark.
- Logs never contain secrets (Redact) or full prompts unless the user enabled it (Prefs.promptForLog).
- Build: `cd android && ./gradlew assembleDebug testDebugUnitTest`; screenshots land in
  `android/app/build/screenshots/`. Look at them after UI changes.
- Wan runs on the CPU through stable-diffusion.cpp (native, `android/app/src/main/cpp`, fetched by
  `native/fetch_sdcpp.sh` at a pinned commit; needs NDK 27.2.12479018 + CMake 3.31.6). Model files and
  their SHA-256 are in `engine/Models.kt`. A model becomes downloadable only after a real run passed.
- docs/HANDOFF.md has the current state, what is unverified, and how to build a model pack.
