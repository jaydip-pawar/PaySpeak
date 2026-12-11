# User Experience & Copy Standards

## 1. Strictly Zero Technical Jargon in App UI
- PaySpeak is built for everyday merchants and consumers, not developers.
- Never show technical implementation details or developer jargon in user-facing UI copy:
  - Do NOT say: "NotificationListenerService", "AccessibilityNodeInfo", "TTS engine", "BroadcastReceiver", "Room DB", "regex", "parser confidence", "foreground service", "WakeLock", "Intent", or raw class/package names.
  - DO say: "Payment alerts", "Voice announcements", "Notification access", "Instant detection", "Keep running in background", "Test voice".
- All user-visible strings must live in `res/values/strings.xml` (no hardcoded display strings in Kotlin or XML layouts) so localization stays clean.

## 2. Never Expose Raw Errors or Exceptions in the UI
- Never print or interpolate raw exceptions, error objects, HTTP codes, or stack traces in UI views (`Toast`, `Snackbar`, `TextView`, dialogs — e.g. never `e.message`, `e.toString()`, or `"Error: $e"`).
- Always map errors to empathetic, helpful, user-friendly messages:
  - Voice/TTS failure: "Unable to play voice alert right now. Please check your phone volume and try again."
  - Permission/setup failure: "Permission is needed to announce payments. Please enable it in Settings."
  - Generic action failure: "Something went wrong. Please try again in a moment."
