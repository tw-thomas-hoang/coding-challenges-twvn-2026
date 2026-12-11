# Shared helpers for single.sh and replicas.sh. Source from last_minute/.
SPIKE=dev/spikes/http-load-and-replicas
K6=$(mise -C "$SPIKE" which k6)
CADDY=$(mise -C "$SPIKE" which caddy)
JVM_OPTS=${JVM_OPTS:--J-Xms2g -J-Xmx2g -J-XX:+UseG1GC}
SERVER_PIDS=()

# start_server <port> <log> [serve flags...]: starts one production server JVM.
start_server() {
  local port=$1 log=$2; shift 2
  # shellcheck disable=SC2086 # JVM_OPTS is a flag list
  mise exec -- clojure $JVM_OPTS -M:ext-http -m last-minute.coding-challenge-4.ext.http-ring \
    serve "$port" ../data --metrics "$@" > "$log" 2>&1 &
  SERVER_PIDS+=("$!")
}

# wait_health <base-url>...: waits up to 60 s for every /health to answer 200.
wait_health() {
  local url
  for url in "$@"; do
    for _ in $(seq 1 600); do curl -fs "$url/health" > /dev/null && continue 2; sleep 0.1; done
    echo "server at $url never became healthy" >&2
    return 1
  done
}

stop_servers() {
  local pid
  for pid in "${SERVER_PIDS[@]}"; do kill "$pid" 2>/dev/null; done
  # The mise launcher does not forward signals to the JVM; stop listeners by port too.
  for pid in $(lsof -t -iTCP:19301-19309 -sTCP:LISTEN 2>/dev/null); do kill "$pid" 2>/dev/null; done
  for pid in "${SERVER_PIDS[@]}"; do wait "$pid" 2>/dev/null || true; done
  SERVER_PIDS=()
}

# port_pid <port>: the JVM listening on <port>.
port_pid() { lsof -t -iTCP:"$1" -sTCP:LISTEN; }

# cpu_s <pid>...: summed CPU seconds (user + system) the processes have used so far.
cpu_s() {
  ps -o time= -p "$(IFS=,; echo "$*")" | awk '{n=split($1,p,":"); s=0; for(i=1;i<=n;i++) s=s*60+p[i]; t+=s} END {printf "%.2f", t}'
}

# step <label-json> <base> <orders/s> <reads/hold> <day> <summary> <results.jsonl> <replica-url>...
# Adds CPU seconds used during the step by the server JVMs and by k6 to the label.
step() {
  local label=$1 base=$2 orders=$3 reads=$4 day=$5 summary=$6 results=$7; shift 7
  local r pids=() before after k6cpu
  for r in "$@"; do curl -fs -X DELETE "$r/metrics" > /dev/null; pids+=("$(port_pid "${r##*:}")"); done
  before=$(cpu_s "${pids[@]}")
  local TIMEFORMAT='%U %S'
  { time BASE=$base ORDERS_PER_S=$orders READS_PER_HOLD=$reads DAY=$day DURATION=${DURATION:-20s} \
      HUBS=$INPUTS/hubs.json RUN_ID="$(basename "$summary" .json)" SUMMARY=$summary \
      "$K6" run --quiet "$SPIKE/lifecycle.js" > "${summary%.json}.log" 2>&1 ; } 2> "${summary%.json}.k6time" || true
  after=$(cpu_s "${pids[@]}")
  k6cpu=$(awk '{printf "%.2f", $1 + $2}' "${summary%.json}.k6time")
  label=$(jq -c --argjson s "$(awk -v a="$after" -v b="$before" 'BEGIN {printf "%.2f", a - b}')" \
    --argjson k "$k6cpu" '. + {server_cpu_s: $s, k6_cpu_s: $k}' <<< "$label")
  mise exec -- bb "$SPIKE/check.clj" "$label" "$summary" "$INPUTS/hubs.json" "$day" "$@" >> "$results"
}
