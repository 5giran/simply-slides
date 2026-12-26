#!/bin/sh
# 직접 만드는 표본 8장(스크린샷·표·그래프)을 찍는다 (perf/image-size/README.md).
# screens.html의 화면을 헤드리스 Chrome으로 열어 PNG로 저장한다. 폭 x 높이와 화면 배율은 아래 목록에 있다.
#   sh perf/image-size/make_screens.sh [저장할 폴더]
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
OUT=${1:-"$HERE/samples"}
CHROME=${CHROME:-"/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"}
PROFILE=$(mktemp -d)
trap 'rm -rf "$PROFILE"' EXIT
mkdir -p "$OUT"

# 파일 이름 / 화면 이름 / 폭 / 높이 / 화면 배율
while read -r name page width height scale; do
	"$CHROME" --headless=new --disable-gpu --hide-scrollbars --allow-file-access-from-files --user-data-dir="$PROFILE" \
		--force-device-scale-factor="$scale" --window-size="$width,$height" --virtual-time-budget=3000 \
		--screenshot="$OUT/$name" "file://$HERE/screens.html#$page" >/dev/null 2>&1
	echo "만듦: $name (${width}x${height}, 배율 $scale)"
done <<LIST
33-made-table.png table 1280 800 2
34-made-lines.png lines 1600 900 1
35-made-dashboard.png dashboard 1280 720 2
36-made-phone-chat.png chat 390 844 3
37-made-phone-list.png list 390 844 3
38-made-code.png code 1440 900 2
39-made-gantt.png gantt 1440 900 2
40-made-report.png report 1920 1080 1
LIST
