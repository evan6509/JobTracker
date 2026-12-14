#!/bin/sh
# Plain-http test server on port 8080, reachable from phones on the same Wi-Fi.
cd "$(dirname "$0")"
IP=$(ipconfig getifaddr en0 2>/dev/null || hostname -I 2>/dev/null | cut -d' ' -f1)
echo "In the app (Settings > Client updates):"
echo "  Server address: http://$IP:8080   (Android emulator: http://10.0.2.2:8080)"
echo "  Upload key:     local-test-key-1234"
UPLOAD_KEY=local-test-key-1234 PORT=8080 exec node server.js
