# helpers for driving Tether over adb
export PATH="$HOME/Android/Sdk/platform-tools:$PATH"
dump() { adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml; }
texts() { dump | grep -o 'text="[^"]\+"' | sed 's/text=//'; }
tap() {  # tap the first node whose text matches exactly
  local b; b=$(dump | grep -o "text=\"$1\"[^>]*bounds=\"[^\"]*\"" | head -1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+')
  [ -z "$b" ] && { echo "NOT FOUND: $1"; return 1; }
  set -- $b; adb shell input tap $(( ($1+$3)/2 )) $(( ($2+$4)/2 ))
}
pref() { adb shell run-as dev.dorki.tether cat shared_prefs/tether.xml | grep -E "$1"; }
