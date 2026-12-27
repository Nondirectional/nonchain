#!/usr/bin/env bash
# Run the same contract against two disposable databases. Never select a pre-existing endpoint.
set -euo pipefail
cd "$(dirname "$0")/../.."
source scripts/local-docker.sh
nonchain_prepare_docker "$@"

password=$(od -An -N24 -tx1 /dev/urandom | tr -d ' \n')
[[ ${#password} = 48 ]]
MYSQL_PASSWORD="$password" nonchain_start_service mysql_id 3306 \
    -e MYSQL_USER=nonchain_it -e MYSQL_DATABASE=nonchain_it -e MYSQL_PASSWORD \
    -e MYSQL_RANDOM_ROOT_PASSWORD=yes mysql:8.0
POSTGRES_PASSWORD="$password" nonchain_start_service postgres_id 5432 \
    -e POSTGRES_USER=nonchain_it -e POSTGRES_DB=nonchain_it -e POSTGRES_PASSWORD postgres:17-alpine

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
        port=$(nonchain_service_port "$mysql_id" 3306)
    else
        port=$(nonchain_service_port "$postgres_id" 5432)
    fi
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
        -Dsurefire.failIfNoSpecifiedTests=false "-Dnonchain.test.jdbc=$db" "-Dnonchain.test.port=$port" test
done
