#!/usr/bin/env bash
set -euo pipefail

DEST_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/crash_logs"
mkdir -p "$DEST_DIR"

if ! command -v adb >/dev/null 2>&1; then
  echo "adb not found in PATH — checking local shared storage only."
  if [ -f "/sdcard/Download/StackCam_Logs/latest_crash.txt" ]; then
    cp -f "/sdcard/Download/StackCam_Logs/latest_crash.txt" "$DEST_DIR/latest_crash.txt"
    echo "Copied /sdcard/Download/StackCam_Logs/latest_crash.txt -> $DEST_DIR/"
  fi
  exit 0
fi

DEVICE_STATE="$(adb get-state 2>/dev/null || true)"
if [ "$DEVICE_STATE" != "device" ]; then
  echo "No adb device connected."
  exit 0
fi

echo "Pulling public Downloads mirror: /sdcard/Download/StackCam_Logs/"
adb pull /sdcard/Download/StackCam_Logs/. "$DEST_DIR/" 2>/dev/null || echo "No public StackCam_Logs found."

echo "Pulling app external files logs: /sdcard/Android/data/com.arnab.stackcam/files/crash_logs/"
adb pull /sdcard/Android/data/com.arnab.stackcam/files/crash_logs/. "$DEST_DIR/" 2>/dev/null || echo "No app crash_logs found (or scoped storage restricted)."

ls -la "$DEST_DIR"
