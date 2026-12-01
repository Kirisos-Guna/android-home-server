#!/bin/bash
# ui.sh: dump visible texts with tap centers from the phone
export MSYS_NO_PATHCONV=1
A="/d/Home server/platform-tools/adb.exe"
"$A" shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
"$A" shell cat /sdcard/ui.xml | tr '>' '\n' | grep -E 'text="[^"]+"' | sed -E 's/.*text="([^"]*)".*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 @ \2 \3 \4 \5/' | awk '{n=NF; x=int(($(n-3)+$(n-1))/2); y=int(($(n-2)+$n)/2); $(n-3)=$(n-2)=$(n-1)=$n=""; print $0 "(" x "," y ")"}'
