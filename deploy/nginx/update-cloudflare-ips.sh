#!/usr/bin/env bash
# Cloudflare IP 대역을 다시 받아 cloudflare-ips.conf를 새로 쓴다. 저장소에서 실행하고 바뀐 내용을 커밋한다.
#   deploy/nginx/update-cloudflare-ips.sh
# 대역이 바뀌면 Lightsail 방화벽의 443 규칙도 같은 목록으로 바꾼다(docs/operations.md "Lightsail 방화벽").
set -euo pipefail

out="$(dirname "$0")/cloudflare-ips.conf"
v4=$(curl -fsS https://www.cloudflare.com/ips-v4)
v6=$(curl -fsS https://www.cloudflare.com/ips-v6)

{
	echo "# Cloudflare IP 대역. 받은 날짜: $(date -u +%Y-%m-%d)"
	echo "# 출처: https://www.cloudflare.com/ips-v4 , https://www.cloudflare.com/ips-v6"
	echo "# 다시 받기: deploy/nginx/update-cloudflare-ips.sh"
	for cidr in $v4 $v6; do
		echo "set_real_ip_from $cidr;"
	done
} >"$out"

echo "$out 갱신: IPv4 $(wc -w <<<"$v4" | tr -d ' ')개, IPv6 $(wc -w <<<"$v6" | tr -d ' ')개"
