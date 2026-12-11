# Signed staged rollout candidate
- Owner signs policy on phone using existing OTA key. No private key uploaded. Percent 0/5/10/25/50/100; signed revision, exact APK target SHA, 30-day expiry.
- Applies to online native delta from B166 and newer only; B165 and older cannot enforce it. Manual AQD files and Android installer already open cannot be remotely revoked. Pausing does not uninstall.
- New clients fail closed for missing, invalid, expired, paused, ineligible or stale policy; check again immediately before launching installer, using background network.
- Owner must have the target signed APK installed to create/change its policy; old target controls require an installed matching target. Do not distribute an older-base feed expecting percentage controls. Policy publication and AQD publication are separate explicit operations. No live policy or APK is published by this change.
- Cohort uses private no-backup random ID; never transmitted. Actual devices and replay/cache behavior need integration testing.
