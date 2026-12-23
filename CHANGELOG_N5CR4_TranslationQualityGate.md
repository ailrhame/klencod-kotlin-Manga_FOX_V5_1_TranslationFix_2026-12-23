# Manga FOX — N5CR4 Translation Quality Gate

## Changes in this build
- Tightened the local Qwen output validator so Arabic-looking but noisy/mostly non-Arabic responses are rejected and retried.
- Added a conservative short-output check for substantial Chinese source strings.
- Added repeated-bigram detection to catch common looping/repetition artifacts.
- Tightened placeholder/replacement-character rejection and runaway expansion checks.
- Strengthened the individual Chinese retry instruction to preserve numbers, names, titles, and avoid invented subjects/gender/context.

## Important limitations
- These checks detect structural quality problems; they cannot prove semantic correctness of an Arabic sentence.
- OCR omissions, wrong OCR text, and bubble geometry still require visual/device testing.
- No Android APK build is claimed: Gradle 8.14 could not be downloaded because `services.gradle.org` was unreachable in the build environment.
