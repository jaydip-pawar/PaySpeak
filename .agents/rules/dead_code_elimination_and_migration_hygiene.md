# Dead Code Elimination & Feature Migration Hygiene

## 1. Mandatory Removal of Superseded & Obsolete Code
- Whenever any feature, screen, architectural flow, or service is updated, refactored, or replaced, you MUST thoroughly remove all old, obsolete, deprecated, or superseded code.
- Do not leave legacy code behind "just in case", commented-out blocks, or orphaned helper methods.

## 2. Eliminate Conflicting Legacy Triggers & Bypasses
- When introducing dedicated interactive flows (such as dedicated permission screens, onboarding steps, or modal confirmations), immediately eliminate any legacy automatic startup calls, background triggers, or parallel code paths that bypass the new flow or invoke native system dialogs prematurely.
- Background services and init methods must never proactively prompt system dialogs or execute privileged operations without explicit user confirmation in the dedicated flow.

## 3. Single Source of Truth & Zero Redundancy
- All operations must flow through the designated new pattern with zero legacy redundant pathways.
- Keep the codebase lean, clean, and modern: prune unused imports, unused local variables, unused XML resources, obsolete configuration flags, and dead methods immediately upon modifying any file.
