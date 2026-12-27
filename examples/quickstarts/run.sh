#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."

case "${1:-}" in
  01) app=openai.MinimalChat ;;
  02) app=model.ImageStream ;;
  03) app=model.StructuredPerson ;;
  04) app=agent.WeatherLoop ;;
  05) app=agent.ParallelBrief ;;
  06) app=agent.SharedAssistant ;;
  07) app=agent.FileComparison ;;
  08) app=agent.DraftApproval ;;
  09) app=workflow.IssueReview ;;
  10) app=rag.Handbook ;;
  *) echo "用法：bash examples/quickstarts/run.sh 01..10 [Maven 选项]" >&2; exit 2 ;;
esac
shift
exec mvn -q -B -ntp -f nonchain-parent/pom.xml -pl ":quickstart-${app%%.*}" -am \
  "$@" -DskipTests "-Dexample=$app" verify
