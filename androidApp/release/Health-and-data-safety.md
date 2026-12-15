# Daylight for Android — Play Console review draft

Package `com.parvg.daylight`. This is an internal draft for the release owner. It has not been submitted.

## Health apps declaration

Daylight is a personal planner with optional, user-configured trackers. The health features cover activity and fitness, nutrition and weight management, period tracking and sleep management. Review the separate local medication reminder, cycle estimates and meditation tracker against the Console’s medication management, reproductive health and relaxation categories too. These local features request no additional Health Connect permissions. Daylight offers personal records and reminders, with no diagnosis or treatment recommendations.

Select the following data types for Health Connect. Each direction is optional and disabled until the user enables it for an eligible tracker.

| Type | Read access and purpose | Write access and purpose |
| --- | --- | --- |
| Exercise sessions | `READ_EXERCISE` adds workout dates, types and durations to Fitness so users can review their sessions. | `WRITE_EXERCISE` records manually logged workouts for the user’s other authorized health apps. |
| Hydration | `READ_HYDRATION` converts water intake into the Water tracker’s stored unit and counts it toward the user’s goal. | `WRITE_HYDRATION` writes manual Water entries in milliliters. One glass equals 250 ml. |
| Sleep sessions | `READ_SLEEP` merges sessions into bedtime and wake time for each night in Sleep. | `WRITE_SLEEP` writes the manual bedtime and wake time as one sleep session. |
| Menstrual flow | `READ_MENSTRUATION` records the heaviest daily flow for the Period tracker. | `WRITE_MENSTRUATION` writes manual light, medium and heavy flow. Spotting and none are excluded. |

Two optional grants support import. `READ_HEALTH_DATA_HISTORY` lets the user populate a newly connected tracker with up to 90 days of history. Without this grant the initial lookback is 30 days. `READ_HEALTH_DATA_IN_BACKGROUND` lets scheduled work update enabled trackers while Daylight is closed. Without that grant updates occur when the app opens. The tracker continues to work when either permission is denied.

Health Connect data is processed locally for the requested feature. Daylight ignores its own Health Connect records during import. Imported, task-generated and notification-generated entries are excluded from export to Health Connect. Revocation prevents new access and retains existing local entries. A restored database requires renewed tracker consent.

## Data safety working answers

| Console topic | Draft response for release review |
| --- | --- |
| Data collected by Daylight or its service providers | No developer-operated collection is implemented. The app has no account, server, ad SDK or analytics SDK. Verify the release manifest and every bundled SDK before final submission. |
| Data shared | No advertising, sale or developer-directed third-party transfer. Users can explicitly send manual records to Health Connect, share exports, or choose a storage provider. Review the Play exceptions for user-initiated transfers and prominent disclosure before selecting the final answer. |
| Health and fitness information | Locally stored entries can include hydration, exercise, menstrual flow and sleep, plus user-defined tracker data. The optional Health Connect exchange above supports app functionality. |
| Personal content, audio and authentication | Task titles, lists, notes, links and alerts stay in the local database. Dictation uses the on-device speech recognizer with microphone consent. Device authentication is performed by Android. Daylight does not receive biometric templates. |
| Retention and deletion | Users can delete entries, empty Recently Deleted, revoke access, clear app storage or uninstall. Health Connect records, exported files and system backup copies have independent controls. No Daylight account exists to delete. |
| Backup and transport | Android Auto Backup and device transfer include the database. Cache and per-install health authorization markers are excluded. User-selected export destinations may be remote. Daylight does not manage those providers’ encryption. Do not claim end-to-end encryption. |

## Release checks

- Supply the publisher’s privacy contact and the public, accessible HTTPS privacy-policy URL. The URL is currently missing. Set `surface_privacy_url` to that URL and use the same policy in Play Console. Verify that the in-app policy and the published policy describe all data flows, backup, revocation and deletion.
- Open the rationale from the system permission screen and Android permission history. Test read-only, write-only, partial history and foreground-only import with sample records. Confirm that revocation and restore require access again.
- Review the signed build’s merged permissions, app content disclosures, SDK dependencies and actual outbound behavior. Record final selections in Play Console only after the release owner approves them.

Reference guidance from [Android Developers on publishing health apps](https://developer.android.com/health-and-fitness/health-connect/publish) and [Play Console Help on Data safety](https://support.google.com/googleplay/android-developer/answer/10787469?hl=en).
