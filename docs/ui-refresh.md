# Interface refresh - 0.4.0

The personal controller now uses one Coolhome visual language: the familiar teal and original AC control icons, white rounded surfaces, a soft neutral page background, and consistent typography and touch targets. This is a reconstruction of the classic interface, not the vendor-signed application or a claim that every original screen is pixel-identical.

## Pages covered

- Login, country selection, consent, password visibility and recovery dialog.
- Home and device cards, empty-device state, pagination, loading and error dialogs.
- AC control header, room reading, connectivity, power, compact target dial, confirmed/pending state, control grid, mode/fan/airflow pickers, More and capability information.
- Scenes landing, separate automation and tap-to-run lists, family labels, status chips, empty/partial results, inspection details and page menus.
- Automation and scene editors, schedules, repeat days, settings, review, confirmation and error dialogs. Existing confirmation, backup and verification rules remain in place.
- Statistics, with an honest unavailable state instead of synthetic energy charts.
- Account, about, official-app shortcut and sign-out confirmation.
- Diagnostics Overview, Devices, Cloud rules, Advanced, forms, exports and simulated state lab.

## Behavior preserved

No cloud endpoints, command payloads, feedback parsing or core state-reconciliation code changed for this refresh. UI relative-temperature intent and device-confirmed values remain separate. Opening cards, menus, details and editors does not execute a scene or change an automation. Automation timestamps display the actual backup completion time, incomplete inspections are not labeled empty, and a missing status is displayed as unavailable.

## Visual review

The optional Android instrumentation gallery (`UiGalleryTest`, explicitly enabled with `instrumentation.captureUi=true`) opens real account pages and form previews without saving or executing anything. It renders the application's own view trees for visual inspection. The empty login preview temporarily hides only the process token and restores it immediately; encrypted persisted session storage is not modified. Captures are private app files and contain no entered login credentials. Live routines are inspected but never submitted.

An expired cloud session encountered before the review was renewed through normal sign-in. The UI automation helper now re-measures fields after keyboard/scroll changes, instead of reusing stale coordinates. See final test logs for the successful review run and read-only device smoke.
