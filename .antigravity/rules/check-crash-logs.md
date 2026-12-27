# Mandatory Pre-Build Crash Log Check

MANDATORY PRE-BUILD CHECK: Before making any code edits or running any Gradle/CMake build in StackCam, ALWAYS check for crash logs in:
1) `/sdcard/Download/StackCam_Logs/latest_crash.txt` (via adb or local storage)
2) `/sdcard/Android/data/com.arnab.stackcam/files/crash_logs/latest_crash.txt`
3) `./crash_logs/latest_crash.txt` (run `scripts/pull_crash_logs.sh` first if an adb device is connected)

If any crash log exists for the current or previous version, diagnose and fix the root cause first and summarize the crash fix in your report.
