from pathlib import Path
import subprocess
base="7acb7d85394d6142858c829fd804e0d6f16effd5"
root="android-native/app/src/main/java/com/aoqat/calendar/"
allowed={root+n for n in ["MainActivity.kt","NativeDeltaActivity.kt","NativeDeltaProgress.kt","NativeUpdateCheckGate.kt","NativeDeltaFeed.kt","NativeDeltaNotice.kt","NativeDeltaNoticeJob.kt","NativeUpdateReports.kt"]}
allowed.update({"android-native/app/build.gradle","android-native/prepare-production-b153.py",".github/workflows/main-b184-update-efficiency-qa.yml","tools/unsigned-b182-b184-rebuild.py","android-native/app/src/test/java/com/aoqat/calendar/NativeUpdateCheckGateTest.kt","tests/main-b184-update-scope.py","release-notes/B184.md"})
changed=set(subprocess.check_output(["git","diff","--name-only",base,"HEAD"],text=True).splitlines())
assert changed<=allowed,changed-allowed
a=Path(root+"NativeDeltaActivity.kt").read_text()
for token in ["NativeDeltaManifest.verify","NativeDeltaCodec.hash(output)","NativeDeltaCodec.hash(apk)","version==target&&version>build","candidate.packageName==packageName","v.isVerified","old.toSet()==verified","NativeRolloutPolicy.requireAllowed","reserveManual(this)"]:
    assert token in a,token
assert all("U09"+x in a for x in "ABCDE")
assert 'reserveAuto(a)' in Path(root+"NativeDeltaFeed.kt").read_text()
assert 'reservePeriodic(this)' in Path(root+"NativeDeltaNoticeJob.kt").read_text()
assert 'setPeriodic(PERIOD)' in Path(root+"NativeDeltaNotice.kt").read_text()
assert 'manualUpdateCheckAvailable' in Path("android-native/prepare-production-b153.py").read_text()
print("B184 scope and security contract checks passed")
