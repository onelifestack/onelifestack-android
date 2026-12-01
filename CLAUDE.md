# OneLifeStack (applicationId com.onelifestack.app; Kotlin package com.onelifestack.android)
Workspace rules: ../CLAUDE.md. Work through the `android-pipeline` skill.
- Done = `../pipeline/bin/loop gate android` passes, plus a device smoke pass.
- Rules live in pure Kotlin (Engine) with a test first. Bug fixes start with a failing test.
- No network, account, analytics or ads without the owner. Permissions: `allowedPermissions` in app/build.gradle.kts.
- 360 dp, touch targets >= 44 dp, text >= 12 sp, light and dark, large font.
- New lesson: `../pipeline/bin/loop lesson propose ...` (the owner approves).
## Where we left off
Plan 4 phase 2b (feat/account-screens): HTTP layer, sign-in and pairing screens, PR #6 review fixes; JVM-tested only, never on a device. Owner items (permissions, deps, ML Kit telemetry) in STATUS.md. Resume from STATUS.md.
