set -x
UDID=$(xcrun simctl list devices booted -j | jq -r '[.devices[][]][0].udid')
A=http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1/projects/demo-manfar/accounts
D="http://127.0.0.1:8080/v1/projects/demo-manfar/databases/(default)/documents"
H='Authorization: Bearer owner'; J='Content-Type: application/json'
curl -s -H "$H" -H "$J" $A -d '{"localId":"adminuid","email":"admin@test.com","password":"secreta1","displayName":"Manuel"}'
curl -s -H "$H" -H "$J" "$D/admins?documentId=adminuid" -d '{}'
curl -s -H "$H" -H "$J" "$D/services?documentId=4" -d '{"fields":{"id":{"integerValue":"4"},"name":{"stringValue":"Combo Total"},"category":{"stringValue":"Combos"},"price":{"integerValue":"32"},"durationMinutes":{"integerValue":"60"},"isActive":{"booleanValue":true}}}'
run() { xcrun simctl terminate "$UDID" com.example.iosApp; SIMCTL_CHILD_MANFAR_EMU=$1 xcrun simctl launch --console-pty "$UDID" com.example.iosApp > "$2" 2>&1 & }
run test build/selftest.log
for i in $(seq 60); do grep -qE "SELFTEST (FIN|FALLO)" build/selftest.log && break; sleep 2; done
sleep 3; xcrun simctl io "$UDID" screenshot build/tras-test.png
run ui build/ui.log; sleep 15; xcrun simctl io "$UDID" screenshot build/sesion-recuperada.png
echo ==== ; cat build/selftest.log | tail -80; echo ====; tail -20 build/ui.log; ls ~/Library/Logs/DiagnosticReports | grep -i iosapp
set +x
for f in pantalla-inicial tras-test sesion-recuperada; do sips -s format jpeg -s formatOptions 55 --resampleWidth 420 build/$f.png --out build/$f.jpg > /dev/null; echo "IMG $f $(base64 -i build/$f.jpg | tr -d '\n')"; done
grep -q "SELFTEST FIN CORRECTO" build/selftest.log
