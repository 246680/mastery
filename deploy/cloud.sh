#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
project=mastery19
tls=deploy/local/cloud/ecs15
mkdir -p "$tls" backend/.dicts
export MASTERY_CLOUD=1
compose=(docker compose -p "$project" -f compose.yaml -f deploy/cloud.yaml)
if [[ -f images.tar.gz || -f deploy/local/reuse-images ]]; then
    export MASTERY_OFFLINE=1
    compose+=(-f deploy/offline.yaml)
fi
case "${1:-status}" in
  init)
    docker compose version
    if [[ ! -f .env ]]; then
      cat >.env <<EOF
DB_PASSWORD=$(openssl rand -hex 32)
PILOT_TAG=0.19.0
MASTERY_INVITE=$(openssl rand -hex 8)
CLOUD_BIND=0.0.0.0
DEEPSEEK_API_KEY=
MASTERY_MODELS=[]
EOF
    fi
    chmod 600 .env
    # Only public model assets must be readable by container UID 10001.
    chmod 755 backend/.dicts
    grep -qx 'PILOT_TAG=0.19.0' .env || { echo "Unexpected .env, use a dedicated directory"; exit 1; }
    if [[ -f images.tar.gz ]]; then
      sha256sum -c offline.sha256
      docker image load -i images.tar.gz
    elif [[ -f deploy/local/reuse-images ]]; then
      docker image inspect mastery-local:0.19.0 mastery-local:pg16-p15 mastery-local:nginx-p15 >/dev/null
    else
      "${compose[@]}" build api
      docker run --rm -v "$PWD/backend/.deps:/srv/backend/.deps" --user "$(id -u):$(id -g)" mastery-local:0.19.0 python -c 'import setup_tutor; setup_tutor.install(True); import runpy; runpy.run_module("fetch_encoder",run_name="__main__")'
    fi
    chmod -R a+rX backend/.deps/761b726dd34fb83930e26aab4e9ac3899aa1fa78 backend/.deps/DeepTutor-1961fbe95a16f03c9e0b79834c4b9344454e42a0
    ;;
  key)
    if [[ -s deepseek.key ]]; then
        chmod 600 deepseek.key
        key=$(tr -d '\r\n' <deepseek.key)
    else
        read -rsp "New DeepSeek API key: " key
        key=${key%$'\r'}
        echo
    fi
    [[ "$key" =~ ^sk-[A-Za-z0-9_-]+$ ]] || exit 1
    grep -vE '^(DEEPSEEK_API_KEY|MASTERY_MODELS)=' .env >.env.next
    printf 'DEEPSEEK_API_KEY=%s\n' "$key" >>.env.next
    echo "MASTERY_MODELS='[{\"base_url\":\"https://api.deepseek.com\",\"model\":\"deepseek-flash\",\"key_env\":\"DEEPSEEK_API_KEY\"}]'" >>.env.next
    mv .env.next .env
    ;;
  start)
    test -s "$tls/server.crt" && test -s "$tls/server.key" || { echo 'Missing paired APK certificate and TLS key'; exit 1; }
    chmod 600 "$tls/server.key"
    openssl x509 -in "$tls/server.crt" -noout -checkend 86400
    "${compose[@]}" config -q
    "${compose[@]}" up -d --no-build --wait
    ;;
  status) "${compose[@]}" ps ;;
  check)
    ip=$(openssl x509 -in "$tls/server.crt" -noout -ext subjectAltName | sed -n 's/.*IP Address:\([0-9.]*\).*/\1/p')
    test -n "$ip"
    curl --noproxy '*' --max-time 12 --fail --silent --show-error --cacert "$tls/server.crt" --connect-to "$ip:18443:127.0.0.1:18443" "https://$ip:18443/health"
    echo
    "${compose[@]}" exec -T api python -c 'import os,json; assert json.loads(os.environ["MASTERY_MODELS"])[0]["model"]=="deepseek-flash" and os.getenv("DEEPSEEK_API_KEY"); print("Advisor config OK")'
    "${compose[@]}" exec -T worker python -c 'import os,tutor_provider; assert tutor_provider.CLOUD and os.getenv("DEEPSEEK_API_KEY"); print("DeepTutor config OK")'
    ;;
  review) shift; "${compose[@]}" exec -T api python review_quiz.py "$@" ;;
  logs) "${compose[@]}" logs --tail 40 api worker encoder proxy ;;
  stop) "${compose[@]}" stop ;;
  backup)
    python3 deploy/snapshot.py backup "backups/cloud-$(date +%Y%m%d-%H%M%S)" --project "$project"
    ;;
  report) "${compose[@]}" exec -T api python week_report.py ;;
  *) echo 'init | key | start | status | check | review | logs | stop | backup | report'; exit 2 ;;
esac
