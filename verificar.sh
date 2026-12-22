set -x
P=com.antunes.remote
adb install -r build/ComandoTV.apk
adb root; sleep 3; adb wait-for-device
adb logcat -c
adb shell am start -W -n $P/.MainActivity; sleep 5; adb shell am force-stop $P
U=$(adb shell stat -c %U /data/data/$P | tr -d '\r')
adb shell "mkdir -p /data/data/$P/shared_prefs; echo '<map><string name=\"host\">10.0.2.2</string><string name=\"name\">TV da sala</string><string name=\"tvs\">[[&quot;10.0.2.2&quot;,&quot;TV da sala&quot;],[&quot;10.0.2.9&quot;,&quot;Box Android&quot;]]</string><string name=\"fav:10.0.2.2\">com.google.android.youtube.tv,com.netflix.ninja,com.antunes.player,com.disney.disneyplus</string></map>' > /data/data/$P/shared_prefs/tv.xml; chown -R $U:$U /data/data/$P/shared_prefs; restorecon -R /data/data/$P"
shot(){ adb exec-out screencap -p > s.png; convert s.png -resize 540x -quality 92 s.jpg; set +x; echo "SHOT-BEGIN $1"; base64 -w 3000 s.jpg | sed 's/^/IMG:/'; echo SHOT-END; set -x; }
tap(){ adb shell uiautomator dump /sdcard/u.xml >/dev/null; B=$(adb exec-out cat /sdcard/u.xml | python3 -c "
import sys,re
s=sys.stdin.read()
for n in re.findall(r'<node[^>]*>',s):
    if ('text=\"'+sys.argv[1]).lower() in n.lower() or ('content-desc=\"'+sys.argv[1]) in n:
        a=list(map(int,re.findall(r'\d+',re.search(r'bounds=\"([^\"]+)',n)[1])));print((a[0]+a[2])//2,(a[1]+a[3])//2);break" "$1"); echo "TAP $1 -> $B"; adb shell input ${2:-tap} $B; sleep 2; }
adb shell dumpsys package $P | grep -m1 versionName
adb shell am force-stop $P; adb shell rm -f /data/data/$P/shared_prefs/update.xml
adb shell am start -W -n $P/.MainActivity; sleep 12
shot oferta
tap Atualizar; shot autorizar
tap Continuar; sleep 2; shot definicoes
tap "Allow from"; sleep 1; adb shell input keyevent 4; sleep 1; shot progresso
sleep 8; shot instalar
tap Update; sleep 10
adb shell dumpsys package $P | grep -m1 versionName | sed 's/^/FINAL /'
adb logcat -d | grep -E "FATAL|E AndroidRuntime" | head
