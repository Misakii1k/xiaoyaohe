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
- Settings and scanner visuals need another browser pass in both themes and at narrow phone sizes after their next migration slice.
