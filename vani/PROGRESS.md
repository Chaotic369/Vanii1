# Vani – progress

Legend: [x] written, [ ] not done. **Nothing here has been compiled or run** (the authoring environment could not reach Google's Maven repo). First step on your machine: `./gradlew assemblePersonalDebug` and fix any compile errors.

- [x] Project skeleton, Gradle wrapper 8.11.1, version catalog, flavors `play` / `personal`, CI workflow
- [x] Data: models, Room (apps, actions, aliases, runs), DataStore settings, Keystore AES-GCM for keys, JSON export/import v1
- [x] Executor: UiNode/ScreenDriver abstraction, node finder (id → text → desc → position), StepExecutor (timeout, retries, verification, cancel)
- [x] AccessibilityService: real driver, gestures, volume-key triggers
- [x] Recorder (events → steps, password fields skipped), floating bubble, review/edit/reorder/variable UI
- [x] Speech with own silence timer, controller (local intents → Gemini plan → approval → run), status pill + Stop
- [x] Wake word service (Porcupine), QS tile, assistant (VoiceInteractionService), floating button
- [x] Gemini client: ListModels, Save & test, plan JSON, function-calling chat, plan validator
- [x] UI: Home (rings, wave grid), Actions, Chat, Settings (collapsible, model dropdown, permissions checklist)
- [x] Unit tests: input substitution, intent matching, plan validation, safety, executor with fake tree
- [ ] Compile + fix errors (needs your machine / CI)
- [ ] Real-device test checklist run (see README)
- [ ] App icon is a placeholder vector; no adaptive icon
- [ ] Permissions not implemented (no feature uses them): SMS, call log, media, camera, location, nearby, calendar, notification access, DND, system settings, usage access, exact alarms
- [ ] Swipe and Back are not captured by the recorder (Android doesn't deliver them as events); add them by hand in the editor

## Round 2 (after first device run)
- [x] Fixed crash on every command: unescaped `{`/`}` in regexes (Android's ICU regex rejects them)
- [x] Controller now catches unexpected errors and shows them instead of crashing
- [x] Fixed invisible text (no Surface => black default content colour) and white chips/"Granted" pills (alpha bug)
- [x] Added RecognitionService `<queries>` (speech availability on Android 11+)
- [x] Bundled original HTML demo (assets + design/) with an in-app preview (Settings > UI demo)

## Round 3
- [x] UI moved to HTML in a WebView + native JSON bridge (WebBridge.kt); custom UI file override; browser preview mode
- [ ] Compose screens (ui/*.kt) now unused; can be deleted once the HTML UI is confirmed on device

## Fix port (automation fallbacks)
Ported from `Vani_Whole_Android_Project` (package `com.example.voiceassistant`) into `com.vani.app.executor`:
- `Automation.kt`: `IntentBypass` (open URL / web search by Intent), `ClipboardPaste`, `ScreenOcr` (screenshot + ML Kit text recognition).
- `SET_TEXT` now focuses and taps the field first, then falls back to clipboard paste if `ACTION_SET_TEXT` is refused.
- New step types `SUBMIT` (Enter/Search: IME action, then Search/Go button, then tap near the keyboard action key), `OPEN_URL`, `WEB_SEARCH`. Wired into the executor, plan validator, Gemini prompts and both step editors.
- `TAP`/`LONG_PRESS` fall back to OCR on a screenshot when no accessibility node matches (Android 11+, needs `canTakeScreenshot`).
- `assets/GeminiLiveToolsSchema.json` copied for reference; the main project has no Live session yet, so it is not wired in.
- Not compiled or run here (no Gradle/Maven access).
