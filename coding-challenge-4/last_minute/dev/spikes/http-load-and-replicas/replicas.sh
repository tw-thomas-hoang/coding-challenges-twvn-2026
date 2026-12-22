#!/usr/bin/env bash
# N local server JVMs behind Caddy, routed randomly or by hub key from the shared table.
# For each N and policy:
#   1. ownership proof (hub policy): a full-capacity hold sent to every replica directly;
#      exactly one replica may accept it per hub.
#   2. oversubscription: large parcels through the balancer on a fresh day; the capacity
#      check runs against bookings acknowledged to the client and confirmed by replicas.
#   3. throughput ladder at READS_PER_HOLD (default 10) for the USL fit.
# Usage (from last_minute/): INPUTS=<prepare.clj out-dir> OUT=<dir> bash dev/spikes/http-load-and-replicas/replicas.sh
set -euo pipefail
source dev/spikes/http-load-and-replicas/lib.sh
: "${INPUTS:?prepare.clj output directory}" "${OUT:?output directory}"
NS=${NS:-"1 2 4 8"}
POLICIES=${POLICIES:-"random hub"}
LADDER=${LADDER:-"4000 8000 12000 16000 24000"}
R=${READS_PER_HOLD:-10}
LB="http://127.0.0.1:19290"
mkdir -p "$OUT"
CADDY_PID=
cleanup() { if [[ -n $CADDY_PID ]]; then stop_owned_tree "$CADDY_PID"; wait "$CADDY_PID" 2>/dev/null || true; fi; stop_servers; }
trap cleanup EXIT

for n in $NS; do
  for policy in $POLICIES; do
    urls=()
    for i in $(seq 1 "$n"); do
      flags=()
      [[ $policy == hub ]] && flags=(--assignment "$INPUTS/assignment-$n.json" --replica-id "r$i")
      start_server $((19300 + i)) "$OUT/server-$n-$policy-r$i.log" ${flags[@]+"${flags[@]}"}
      urls+=("http://127.0.0.1:$((19300 + i))")
    done
    wait_health "${urls[@]}"
    require_free_port 19290
    "$CADDY" run --config "$INPUTS/Caddyfile-$n-$policy" --adapter caddyfile > "$OUT/caddy-$n-$policy.log" 2>&1 &
    CADDY_PID=$!
    wait_health "$LB"

    # 1. Direct last-capacity race: one full-capacity hold per hub to every replica.
    proof_day=2025-12-01
    jq -c '.hubs[] | select(.capacity_g != null)' "$INPUTS/hubs.json" | while read -r h; do
      for u in "${urls[@]}"; do
        body=$(jq -c --arg u "$u" --arg d "$proof_day" \
          '{hold_id: ("proof-" + .route_key + "-" + ($u | split(":")[2])), account_id: "proof",
            vehicle, hub, day: $d, weight_g: .capacity_g}' <<< "$h")
        code=$(curl -s -o /dev/null -w '%{http_code}' -H 'Content-Type: application/json' -d "$body" "$u/holds")
        printf '%s\t%s\t%s\t%s\t%s\n' "$n" "$policy" "$(jq -r .route_key <<< "$h")" "$u" "$code"
      done
    done >> "$OUT/ownership-proof.tsv"

    # 2. Oversubscription with 5 kg parcels: each hub-day fills after 8 to 20 bookings.
    label=$(printf '{"phase":"oversubscribe","n":%d,"policy":"%s","reads_per_hold":0,"orders":200}' "$n" "$policy")
    WEIGHT_G=5000 DURATION=10s step "$label" "$LB" 200 0 2025-12-02 "$OUT/over-$n-$policy.json" \
      "$OUT/results.jsonl" "${urls[@]}"

    # 3. Throughput ladder; warmup on its own day first.
    DURATION=15s step '{"phase":"warmup"}' "$LB" 300 "$R" 2025-10-01 "$OUT/warm-$n-$policy.json" /dev/null "${urls[@]}"
    i=0
    for rps in $LADDER; do
      i=$((i + 1))
      orders=$(( rps / (R + 2) ))
      day=$(date -j -v+"${i}"d -f %Y-%m-%d 2025-11-10 +%Y-%m-%d 2>/dev/null || date -d "2025-11-10 + $i day" +%Y-%m-%d)
      label=$(printf '{"phase":"ladder","n":%d,"policy":"%s","reads_per_hold":%d,"target_rps":%d,"orders":%d,"day":"%s"}' \
        "$n" "$policy" "$R" "$rps" "$orders" "$day")
      step "$label" "$LB" "$orders" "$R" "$day" "$OUT/ladder-$n-$policy-$rps.json" "$OUT/results.jsonl" "${urls[@]}"
    done
    stop_owned_tree "$CADDY_PID"; wait "$CADDY_PID" 2>/dev/null || true; CADDY_PID=
    stop_servers
  done
done
