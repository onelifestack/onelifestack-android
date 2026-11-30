# OneLifeStack (applicationId com.onelifestack.app; Kotlin package com.onelifestack.android)
Workspace rules: ../CLAUDE.md. Work through the `android-pipeline` skill.
- Done = `../pipeline/bin/loop gate android` passes, plus a device smoke pass.
- Rules live in pure Kotlin (Engine) with a test first. Bug fixes start with a failing test.
- No network, account, analytics or ads without the owner. Permissions: `allowedPermissions` in app/build.gradle.kts.
- 360 dp, touch targets >= 44 dp, text >= 12 sp, light and dark, large font.
- New lesson: `../pipeline/bin/loop lesson propose ...` (the owner approves).
## Where we left off
Created from the template. Nothing is built yet. Resume from STATUS.md.
