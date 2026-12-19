from pathlib import Path
import subprocess
base="0e86d2cce466be4f87339018eed0ab183d1698e6"
root="android-native/app/src/main/java/com/aoqat/calendar/"
allowed={root+"NativeUpdateReports.kt",root+"ReportSyncPolicy.kt",
"android-native/app/src/test/java/com/aoqat/calendar/ReportSyncPolicyTest.kt",
"android-native/app/build.gradle","android-native/prepare-production-b153.py",
".github/workflows/main-b185-report-traffic-qa.yml","tests/main-b185-report-traffic-scope.py",
"release-notes/B185.md","backend/b185-report-batch.sql"}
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
r=Path(root+"NativeUpdateReports.kt").read_text()
for token in ["aoqat_update_submit_batch","status==404||status==405","confirmedSequences","if(accepted<count)","if(!registrationDue(o,build,now))return true","aoqat_group_consent_set"]:
    assert token in r,token
sql=Path("backend/b185-report-batch.sql").read_text()
for token in ["SECURITY INVOKER","SET search_path TO ''","public.aoqat_update_submit(p_id, p_secret, item)","NOT BETWEEN 1 AND 16","FROM PUBLIC, anon, authenticated, service_role"]:
    assert token in sql,token
assert "CREATE OR REPLACE" not in sql and "ALTER TABLE" not in sql
assert changed==allowed,(changed,allowed)
print("B185 isolated report traffic scope and inherited OTA security checks passed")
