# DailyLedger v2.0.2

## Updates

- Fixed archive closing balances so money lent and loan repayments are stored with every salary-cycle and calendar archive. Legacy app-generated cloud backups are repaired only when their loan entries prove the missing amount exactly; corrupt backups are still rejected.
- Corrected refund totalling in the month calendar and owner filtering for loan insights.
- Edit-triggered cloud backup is no longer skipped by the three-hour check.
- Closed the PIN-only biometric bypass, added background re-lock, durable progressive PIN cooldown, and PBKDF2 PIN hashing with legacy migration.
- Fixed the load-error Sign out button and CSV formula injection while preserving negative amounts.
- Added Settings > Check for updates using public DailyLedger GitHub releases, with release/APK verification and Android installer confirmation.

## Compatibility

- Android package: `com.sadique.dailyledger`; version `2.0.2` (versionCode `53`).
- Database and backup format are v12. Older app versions cannot restore a v12 backup or downgrade the v12 database.
- Existing v2.0.1 installs do not have the in-app updater yet, so v2.0.2 must be installed manually once; later releases can be checked in the app.
- The APK uses the existing repository signing keys and verified Android signing lineage so installed copies can update in place.
- This GitHub APK release is not a Google Play Store publication.
