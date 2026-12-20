# Material 3 Expressive migration

Updated: 2026-12-20

## Goal

Move 小药盒 toward Material 3 Expressive while preserving real medication data and existing reminder, sync, assistant, backup, and update behavior throughout the migration.

The production app remains the current Capacitor and TypeScript application until a replacement screen has real repository access and passes its business flow checks. Compose sample data and placeholder screens are development material only.

## Current foundation

- `design/design.md` defines the Material 3 Expressive direction and staged migration contract.
- `src/ui/styles/tokens.css` now provides Material semantic color roles, shape steps, and elevation levels for the existing interface.
- `src/ui/styles/primitives.css` uses those roles for shared cards, buttons, segmented controls, inputs, and bottom sheets.
- `src/ui/styles/pages/today.css` applies the new roles to the Today page date rail, progress card, meal filters, medication rows, empty state, and primary check-in actions.
- `src/ui/styles/shell.css`, `src/ui/styles/pages/medications.css`, and `src/ui/styles/pages/inventory.css` now use the shared solid surfaces, shape scale, readable type roles, and 48px navigation/filter targets on the medication and inventory paths.
- The settings profile and primary category groups now use solid token surfaces, larger category icon containers, and 48px or larger interactive targets.
- Scanner and settings decoration, plus the medication editor NLU glow, now use solid semantic fills without blur filters or radial/conic gradients.
- The shared tap token and live button/role-button hit areas now use 48px. Picker rows, segmented controls, search clear, form inputs, and stepper controls follow the same baseline. Stepper buttons retain 48px hit areas while the full control remains aligned with adjacent fields.
- The history calendar now scrolls within its card on narrow phones so its seven day columns remain 48px wide without causing page-level horizontal overflow.
- The scan banner now uses a solid semantic surface, pill counter actions keep 48px targets at narrow and short viewports, and the medication and sorting wizards use a centered step label with a thin segmented progress track.
- The inventory overview action is now a keyboard-operable shared button. Restock preset buttons keep 48px targets. Scanner secondary actions and compatibility button/card states use solid semantic surfaces.
- Removed remaining active decorative gradients from legacy status buttons and the inventory sticky action edge. Profile card base rules now use the same solid surface as their final override.
- AI source links now extend to the shared 48px target, skipped statistics use an opaque surface token, and the design contract matches the implemented medication action class. Profile rename also uses the shared target size.
- The design spec now describes solid primary emphasis surfaces. Settings text actions and reminder period delete buttons use the shared 48px size, with an E2E guard for custom-period deletion and paired-device sharing.
- Assistant search source callouts use compact solid pills, and the progress ring keeps the shared readable label size in its full state.
- Existing route, database, reminder, sync, media, AI, and update behavior stays on its current implementation.

## Migration order

1. Align shared color, typography, shape, elevation, and motion tokens across CSS and Compose.
2. Migrate the Today screen as a vertical slice with real schedule data, medication check-in, undo, and notification cancellation.
3. Migrate medication and inventory flows, then sorting, history, settings, and the assistant.
4. Implement and verify an idempotent data migration path before changing Android's main activity.
5. Retire the existing WebView entry only after core flows, reminders, sync, backup, AI, updates, and media bridges pass device verification.

## Acceptance points

- Keep 48px minimum interactive targets, safe-area handling, non-wrapping status labels, keyboard behavior, and reduced-motion support.
- Keep primary, error, success, and warning semantics separate and readable in both color modes.
- Do not show fabricated medication, adherence, inventory, or sync data in production screens.
- Compare release size and preserve the existing signing and updater contracts when a release is prepared.
- Validate each migrated business flow against its existing implementation before removing that implementation.

## Current risks

- The other local `feature/android-native-m3e` worktree has a Compose prototype with placeholder medication, sorting, and inventory screens.
- Its proposed IndexedDB-to-Room migration does not yet have an implemented protocol or verified recovery path.
- Capacitor plugins currently provide reminders, LAN sync and APK distribution, speech, image saving, and other native bridges.
- A product version bump and release artifacts belong to a complete user-facing release, not this design-system foundation work.
- Medication and inventory browser preview has no user medication records, so card states with real stock values still need verification using a controlled local fixture or user-provided test account.
- Visual acceptance still needs to cover every settings subpage, populated inventory states, history, and assistant content in both themes. Current E2E checks use isolated fixtures and do not replace physical Android verification.
- The native Compose prototype remains on a separate worktree and is not production-ready. Real data access and device verification remain necessary before any Android entry-point change.
- The user clarified that the product goal is to reduce Web code to nearly zero and use native Android. The current worktree's Material 3 changes are still Web UI changes, so browser acceptance is only a baseline for the existing app and does not fulfill the native goal.
- Read-only inspection of `feature/android-native-m3e` found an uncommitted Compose prototype. Its `MainActivity.kt` launches Compose, but its app module still includes Capacitor, and `MedboxApp.kt` uses sample medication data and Phase 3 placeholders. No Room/DataStore data layer or complete core medication flows were found in that prototype. It is not ready to replace the current production WebView app.

## Latest verified slice

- `npm run build`: passed, including typecheck and production web bundle. The existing mixed dynamic/static import warning for `reminderPeriodsRepo.ts` remains.
- `npm test`: 122 files and 864 tests passed.
- Targeted Playwright regression: 112 tests passed across phone, tablet landscape, and desktop projects. Coverage included 320px/390px layouts, pill counter, camera actions, assistant cards, medication form alignment, settings layout, and a 48px visible-button check on Today.
- The expanded cross-route, light/dark 48px hit-area audit passes at 320px. It covers Today, medications, scan, inventory, history, settings, appearance, reminders, AI, and sync.
- Latest verification after the inventory and legacy-style fixes: `npm test` passed (122 files / 864 tests), `npm run build` passed, the full viewport suite passed (64 tests), and the new inventory keyboard/preset target check passed in all four Playwright projects.
- History and AI card audit found the status, surface, and calendar rules already aligned. The source-link target and skipped-state surface identified in that audit are included in the latest changes.
- The custom reminder delete target check passed on all four Playwright projects. The LAN sharing target and sync layout check also passed on all four projects when run with a single worker.
- AI assistant card regression passed 16/16 across phone-320, phone-390, tablet-landscape, and desktop. The search-source link target assertion is included and passed at the 48px baseline.
- A source scan found no blur filters or active decorative gradients in migrated pages. The two gradients remaining in `primitives.css` draw the chevron on the legacy native-select fallback.
- No Android package was produced and no remote push or release was performed. Product version remains `1.4.3` / versionCode `111`.
- Full Playwright regression: 256/256 passed across phone-320, phone-390, tablet-landscape, and desktop (single worker, about 9.5 minutes).
