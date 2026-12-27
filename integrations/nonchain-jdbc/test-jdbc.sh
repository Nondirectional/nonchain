#!/usr/bin/env bash
# Run the same contract against two disposable databases. Never select a pre-existing endpoint.
set -euo pipefail
cd "$(dirname "$0")/../.."
# A loopback publication is local to the daemon. Resolve the context once and pin a local socket.
endpoint=${DOCKER_HOST:-}
if [[ -n ${DOCKER_CONTEXT:-} || -z "$endpoint" ]]; then
    endpoint=$(docker context inspect --format '{{(index .Endpoints "docker").Host}}')
fi
if [[ "$endpoint" != unix:///* || ! -S "${endpoint#unix://}" ]]; then
    echo "The JDBC test requires a local Docker Unix socket." >&2
    exit 1
fi
unset DOCKER_CONTEXT
export DOCKER_HOST="$endpoint"

mysql_id=
postgres_id=
cleanup() {
    local id status=0
    for id in "$mysql_id" "$postgres_id"; do
        if [[ -n "$id" ]]; then
            docker stop "$id" >/dev/null || status=1
        fi
    done
    return "$status"
}
trap cleanup EXIT
trap 'exit 1' INT TERM HUP

password=$(od -An -N24 -tx1 /dev/urandom | tr -d ' \n')
[[ ${#password} = 48 ]]
mysql_id=$(MYSQL_PASSWORD="$password" docker run --rm --detach -p 127.0.0.1::3306 \
    -e MYSQL_USER=nonchain_it -e MYSQL_DATABASE=nonchain_it -e MYSQL_PASSWORD \
    -e MYSQL_RANDOM_ROOT_PASSWORD=yes mysql:8.0)
postgres_id=$(POSTGRES_PASSWORD="$password" docker run --rm --detach -p 127.0.0.1::5432 \
    -e POSTGRES_USER=nonchain_it -e POSTGRES_DB=nonchain_it -e POSTGRES_PASSWORD postgres:17-alpine)

ready() {
    if [[ "$1" = mysql ]]; then
        docker exec "$mysql_id" sh -c \
            'MYSQL_PWD=$MYSQL_PASSWORD mysql -h127.0.0.1 -u nonchain_it -e "SELECT 1" nonchain_it'
    else
        docker exec "$postgres_id" sh -c \
            'PGPASSWORD=$POSTGRES_PASSWORD psql -h127.0.0.1 -U nonchain_it -X -c "SELECT 1" nonchain_it'
    fi
}

for db in mysql postgres; do
    if [[ "$db" = mysql ]]; then
        address=$(docker port "$mysql_id" 3306/tcp)
    else
        address=$(docker port "$postgres_id" 5432/tcp)
    fi
    [[ "$address" =~ ^127\.0\.0\.1:[1-9][0-9]*$ ]]
    for attempt in {1..90}; do
        if ready "$db" >/dev/null 2>&1; then
            break
        fi
        if [[ "$attempt" = 90 ]]; then
            echo "The temporary $db instance did not become ready." >&2
            exit 1
        fi
        sleep 1
    done
    echo "Testing nonchain-jdbc on $db"
    NONCHAIN_TEST_JDBC_PASSWORD="$password" mvn -B -ntp -f nonchain-parent/pom.xml -pl :integration-tests -am "$@" \
        '-Dtest=SessionStoreContractTest,TraceStoreContractTest,JdbcConcurrencyTest,JdbcFailureTest,PersonalAgent*Test' \
        -Dsurefire.failIfNoSpecifiedTests=false "-Dnonchain.test.jdbc=$db" "-Dnonchain.test.port=${address##*:}" test
done
