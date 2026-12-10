#!/usr/bin/env bash
# Reconstructed from the historical report. Not an original probe or a recorded run.
# Usage: P=<port> bash reconstructed.sh [F5|F6|F8|F9|F10|F11|F12|all]
# Use a fresh historical server. Requests are bounded by lib.sh's five-second timeout.
. "$(dirname "$0")/lib.sh"
Q='vehicle=motorbike&hub=Qu%E1%BA%A3ng%20Nam&day=2025-06-29&now_epoch_s=1751241602'
COMMON='"vehicle":"motorbike","hub":"Quảng Nam","day":"2025-06-29","now_epoch_s":1751241600'
probe() {
  case "$1" in
    F5)
      post /holds '{"hold_id":"recon-dup","account_id":"shop-A","vehicle":"motorbike","hub":"Quảng Nam","day":"2025-06-27","weight_g":3000,"now_epoch_s":1751241600}'
      post /holds '{"hold_id":"recon-dup","account_id":"shop-B","vehicle":"motorbike","hub":"Quảng Nam","day":"2025-06-28","weight_g":15000,"now_epoch_s":1751241601}'
      run "$B/hub-state?vehicle=motorbike&hub=Qu%E1%BA%A3ng%20Nam&day=2025-06-28&now_epoch_s=1751241602"
      ;;
    F6)
      post /holds "{$COMMON,\"hold_id\":\"recon-release\",\"weight_g\":20000}"
      post /holds/release '{"hold_id":"recon-release","vehicle":"motorbike","hub":"Quang Nam","day":"2025-06-29","now_epoch_s":1751241601}'
      run "$B/hub-state?$Q"
      ;;
    F8)
      for hub in Atlantis 'Quang Nam'; do
        post /holds "{\"hold_id\":\"recon-$hub\",\"vehicle\":\"motorbike\",\"hub\":\"$hub\",\"day\":\"2025-06-29\",\"weight_g\":1000,\"now_epoch_s\":1751241600}"
      done
      post /holds '{"hold_id":"recon-before-board","vehicle":"motorbike","hub":"Quảng Nam","day":"2025-05-01","weight_g":1000,"now_epoch_s":1751241600}'
      post /holds '{"hold_id":"recon-missing-hub","vehicle":"motorbike","day":"2025-06-29","weight_g":1000,"now_epoch_s":1751241600}'
      post /holds '{"hold_id":"recon-wrong-vehicle","vehicle":"truck","hub":"Quảng Nam","day":"2025-06-29","weight_g":1000,"now_epoch_s":1751241600}'
      run "$B/hub-state?vehicle=motorbike&hub=Atlantis&day=2025-06-29&now_epoch_s=1751241602"
      run "$B/hub-state?vehicle=motorbike&day=2025-06-29&now_epoch_s=1751241602"
      run "$B/hub-state?vehicle=motorbike&hub=Qu%E1%BA%A3ng%20Nam&day=1999-01-01&now_epoch_s=1751241602"
      ;;
    F9)
      # Keep the method probe independent of F6's active reservation in an all run.
      local COMMON=${COMMON//2025-06-29/2025-06-24} Q=${Q//2025-06-29/2025-06-24}
      run -X GET -H 'Content-Type: application/json' --data-binary "{$COMMON,\"hold_id\":\"recon-method\",\"weight_g\":5000}" "$B/holds"
      run -X DELETE -H 'Content-Type: application/json' --data-binary "{$COMMON,\"hold_id\":\"recon-method\"}" "$B/holds/book"
      run -X POST "$B/hub-state?$Q"
      run -I "$B/hub-state?$Q"
      ;;
    F10)
      # Keep encoded-path booking independent of the release and method probes.
      local COMMON=${COMMON//2025-06-29/2025-06-25} Q=${Q//2025-06-29/2025-06-25}
      post /holds/cancel '{}'
      post /holds/cancel '{"hold_id":"partial","vehicle":"motorbike"}'
      post /holds/cancel "{$COMMON,\"hold_id\":\"recon-path\",\"weight_g\":1000}"
      run "$B/hub-state/anything?$Q"
      run "$B/hub-stateXYZ?$Q"
      post /holds "{$COMMON,\"hold_id\":\"recon-encoded-path\",\"weight_g\":1000}"
      post /holds%2Fbook "{$COMMON,\"hold_id\":\"recon-encoded-path\"}"
      ;;
    F11)
      run -i --path-as-is "$B/hub-state?vehicle=motorbike&hub=%E0%A4%A&day=2025-06-29&now_epoch_s=1751241602"
      run -i --path-as-is "$B/hub-state?vehicle=motorbike&hub=100%&day=2025-06-29&now_epoch_s=1751241602"
      run -i "$B/nope"
      ;;
    F12)
      run "$B/hub-state?vehicle=truck&$Q"
      run "$B/hub-state?$Q&hub=Atlantis"
      run "$B/hub-state?$Q&day=2025-06-13"
      ;;
    *) printf 'Unknown finding: %s\n' "$1" >&2; return 2 ;;
  esac
}
if [ "${1:-all}" = all ]; then
  for f in F5 F6 F8 F9 F10 F11 F12; do printf '\n## Reconstructed %s\n' "$f"; probe "$f"; done
else
  probe "$1"
fi
