#!/usr/bin/env bash
# Shared by the two integration launchers. A published loopback port is local to the daemon.
nonchain_prepare_docker() {
    local endpoint=${DOCKER_HOST:-} option
    if [[ -n ${DOCKER_CONTEXT:-} || -z "$endpoint" ]]; then
        endpoint=$(docker context inspect --format '{{(index .Endpoints "docker").Host}}')
    fi
    if [[ "$endpoint" != unix:///* || ! -S "${endpoint#unix://}" ]]; then
        echo "Integration tests require a local Docker Unix socket." >&2
        return 1
    fi
    unset DOCKER_CONTEXT
    export DOCKER_HOST="$endpoint"

    nonchain_pull=missing
    for option in "$@"; do
        case "$option" in -o|--offline) nonchain_pull=never ;; esac
    done
    nonchain_ids=$(mktemp -d)
    trap nonchain_stop_services EXIT
    trap 'exit 1' INT TERM HUP
}

nonchain_start_service() {
    local variable=$1 port=$2 container
    shift 2
    # A signal may arrive before the shell can assign the result of docker run.
    docker run --rm --detach --pull="$nonchain_pull" --cidfile "$nonchain_ids/$variable.cid" \
        -p "127.0.0.1::$port" "$@" >/dev/null
    container=$(cat "$nonchain_ids/$variable.cid")
    [[ "$container" =~ ^[a-f0-9]{64}$ ]]
    printf -v "$variable" '%s' "$container"
}

nonchain_service_port() {
    local address
    address=$(docker port "$1" "$2/tcp") || return 1
    if [[ ! "$address" =~ ^127\.0\.0\.1:([1-9][0-9]{0,4})$ ]] || (( BASH_REMATCH[1] > 65535 )); then
        echo "Expected a single IPv4 loopback port for the temporary container." >&2
        return 1
    fi
    printf '%s\n' "${BASH_REMATCH[1]}"
}

nonchain_stop_services() {
    local result=$? file container
    trap '' INT TERM HUP
    for file in "$nonchain_ids"/*.cid; do
        [[ -f "$file" ]] || continue
        container=$(cat "$file") || container=
        if [[ "$container" =~ ^[a-f0-9]{64}$ ]]; then
            docker stop "$container" >/dev/null || result=1
        else
            result=1
        fi
        rm -f -- "$file" || result=1
    done
    rmdir -- "$nonchain_ids" || result=1
    exit "$result"
}
