# Process ownership is ancestry, never the port a process happens to hold.
require_free_port() {
  if lsof -tiTCP:"$1" -sTCP:LISTEN >/dev/null 2>&1; then
    echo "port $1 is already occupied" >&2
    return 1
  fi
}
owned_by() {
  local pid=$1 root=$2 matched=0
  # A root is owned only while its ancestry still reaches this run's shell.
  # This also protects recursive cleanup from an exited root's recycled PID.
  [[ $pid != "$$" && $root != "$$" ]] || return 1
  while [[ $pid =~ ^[0-9]+$ ]] && (( pid > 1 )); do
    if [[ $pid == "$$" ]]; then
      [[ $matched == 1 ]]
      return
    fi
    [[ $pid == "$root" ]] && matched=1
    pid=$(ps -o ppid= -p "$pid" | tr -d ' ')
  done
  return 1
}
owned_listener() {
  local pid
  pid=$(lsof -tiTCP:"$1" -sTCP:LISTEN) || return 1
  [[ $pid != *$'\n'* ]] && owned_by "$pid" "$2" || return 1
  printf '%s\n' "$pid"
}
signal_owned() {
  owned_by "$2" "$3" || return 1
  kill -"$1" "$2"
}
stop_owned_tree() {
  local root=$1 child
  # Stop the launcher first so it cannot spawn more descendants during cleanup.
  signal_owned STOP "$root" "$root" 2>/dev/null || return 0
  for child in $(pgrep -P "$root" 2>/dev/null); do
    owned_by "$child" "$root" && stop_owned_tree "$child"
  done
  signal_owned TERM "$root" "$root" 2>/dev/null || true
  signal_owned CONT "$root" "$root" 2>/dev/null || true
  # TERM may be ignored by a launcher or a paused JVM. Do not leave either behind.
  signal_owned KILL "$root" "$root" 2>/dev/null || true
}
