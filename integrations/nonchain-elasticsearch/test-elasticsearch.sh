#!/usr/bin/env bash
# Creates a single local, disposable test node. No pre-existing cluster or credentials are used.
set -euo pipefail
cd "$(dirname "$0")/../.."
id=$(docker run --rm --detach -p 127.0.0.1::9200 \
    -e discovery.type=single-node -e xpack.security.enabled=false \
    -e 'ES_JAVA_OPTS=-Xms512m -Xmx512m -XX:ActiveProcessorCount=4' \
    docker.elastic.co/elasticsearch/elasticsearch:9.5.5)
cleanup() {
    docker stop "$id" > /dev/null
}
trap cleanup EXIT
address=$(docker port "$id" 9200/tcp)
[[ "$address" =~ ^127\.0\.0\.1:[0-9]+$ ]]
endpoint="http://$address"
for attempt in {1..100}; do
    if curl --noproxy '*' -fsS --max-time 3 "$endpoint/_cluster/health?wait_for_status=yellow&timeout=1s" \
        > /dev/null 2>&1; then
        mvn -B -ntp -f nonchain-parent/pom.xml -pl :nonchain-elasticsearch -am "$@" \
            -Dtest=ElasticsearchIT -Dsurefire.failIfNoSpecifiedTests=false \
            "-Dnonchain.test.elasticsearch=$endpoint" test
        exit 0
    fi
    sleep 1
done
echo "The temporary Elasticsearch node did not become ready." >&2
exit 1
