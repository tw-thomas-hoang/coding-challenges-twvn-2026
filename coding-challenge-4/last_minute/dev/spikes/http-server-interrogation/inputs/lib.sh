# Source me: P=<port> . lib.sh
B="http://127.0.0.1:${P:?set P}"
# run <curl args...>: prints the exact curl command, response body, status and curl exit code.
run() {
  printf '\n$ curl -sS --max-time 5'; printf ' %q' "$@"; printf '\n'
  curl -sS --max-time 5 -w '\n[HTTP %{http_code}]' "$@" 2>&1
  printf ' [curl exit %s]\n' "$?"
}
post() { run -X POST -H 'Content-Type: application/json' --data-binary "$2" "$B$1"; }
