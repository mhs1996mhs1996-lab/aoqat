# AOQAT — native delta / production only (B156+)

The existing signed web OTA stays on `production-ota` and still uses the build-specific WebUpdates namespace. Native delta is a separate manual check/download/import mechanism on `production-delta`. B156 embeds the exact signed B155 OTA2 assets to avoid reverting the interface. The production OTA publisher must use the new build directory for later OTA changes.

The owner must keep an exact signed copy of each distributed APK. A new native version is built and signed using the **same APK certificate**; Android cannot safely modify native installed code or bypass package signature checks. The device downloads only a binary patch and reconstructs the exact signed target in its private cache. Android's normal installation approval is required. This is not Google Play or a silent updater. Native APK rebuild on the publisher side remains required.

Generate on a trusted machine with Android SDK build-tools (apksigner/aapt), Python 3, and OpenSSL. Use the existing encrypted production OTA V2 PEM on the owner device; do not upload it:

```sh
python3 android-native/tools/make-native-delta.py old-signed.apk new-signed.apk --key /local/aoqat-update-private-v2.pem --out output
```

The tool verifies both APK signatures, package and increasing version, reconstructs and compares target bytes, checks the production key fingerprint, and signs a domain-separated manifest. It never publishes. Publish the two reviewed files together only under `production-delta:android-updates/native-delta/build-<baseBuild>/manifest.json` and `patch.aqd`. Keep individual patch files below 48 MiB; if savings are poor or the exact base differs, use the full signed APK. Users can also import the same .aqd locally. Do not alter existing OTA or pilot branches.

For the first end-to-end test, sign B156 and a strictly higher reviewed build with the same certificate, generate a real patch, install over B156 without uninstalling, verify user data and prayer alarms, and test invalid patch, wrong base, network interruption, and denied install permission. No delta is published until that test is successful. No private keys or unsigned APKs in production feeds.
