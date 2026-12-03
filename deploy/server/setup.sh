#!/usr/bin/env bash
# 새 서버(Ubuntu 24.04)를 한 번 준비한다. 여러 번 실행해도 결과가 같다.
#   curl -fsSL https://raw.githubusercontent.com/5giran/simply-slides/main/deploy/server/setup.sh -o setup.sh
#   less setup.sh && sudo bash setup.sh
#
# 하는 일: Docker 설치, deploy 사용자와 디렉터리, .env·backup.env 자리(권한 600), 스왑 2GB,
#          SSH 비밀번호 로그인 끄기, 자동 보안 업데이트 확인, Docker 로그 크기 상한, 배포·백업 타이머 등록.
# 하지 않는 일: 비밀 값 넣기. 끝나면 사람이 채울 파일 목록을 출력한다.
set -euo pipefail

ROOT=/opt/simply-slides
REPO_URL=https://github.com/5giran/simply-slides.git

if [[ $EUID -ne 0 ]]; then
	echo "sudo로 실행한다" >&2
	exit 1
fi

step() { echo; echo "== $*"; }

step "Docker (공식 apt 저장소)"
if ! command -v docker >/dev/null; then
	apt-get update -q
	apt-get install -y -q ca-certificates curl git
	install -m 0755 -d /etc/apt/keyrings
	curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
	chmod a+r /etc/apt/keyrings/docker.asc
	# shellcheck disable=SC1091
	echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/ubuntu $(. /etc/os-release && echo "$VERSION_CODENAME") stable" \
		>/etc/apt/sources.list.d/docker.list
	apt-get update -q
	apt-get install -y -q docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
fi
docker --version

step "Docker 로그 크기 상한 (컨테이너마다 10MB x 3개)"
# 디스크가 로그로 차는 것을 막는다. 이미 파일이 있으면 건드리지 않는다.
if [[ ! -f /etc/docker/daemon.json ]]; then
	cat >/etc/docker/daemon.json <<'EOF'
{
  "log-driver": "json-file",
  "log-opts": { "max-size": "10m", "max-file": "3" }
}
EOF
	systemctl restart docker
fi
systemctl enable --now docker >/dev/null

step "deploy 사용자와 디렉터리"
# docker 그룹은 사실상 root 권한이다. 배포 스크립트와 백업만 이 사용자로 돈다(SSH 로그인 키는 두지 않는다).
if ! id deploy >/dev/null 2>&1; then
	useradd --system --create-home --home-dir /home/deploy --shell /usr/sbin/nologin deploy
fi
usermod -aG docker deploy
install -d -o deploy -g deploy -m 755 "$ROOT" "$ROOT/state" "$ROOT/state/public"
# 원본 인증서 파일은 root만 읽는다(600). nginx 컨테이너(root로 시작)가 읽는다.
# deploy 사용자는 파일이 있는지만 볼 수 있다(디렉터리 750).
install -d -o root -g deploy -m 750 "$ROOT/certs"
if [[ ! -d $ROOT/repo/.git ]]; then
	sudo -u deploy git clone --quiet "$REPO_URL" "$ROOT/repo"
fi

step ".env 자리 (권한 600, 값은 사람이 채운다)"
if [[ ! -f $ROOT/.env ]]; then
	install -o deploy -g deploy -m 600 "$ROOT/repo/deploy/server/env.prod.example" "$ROOT/.env"
fi
if [[ ! -f $ROOT/backup.env ]]; then
	install -o deploy -g deploy -m 600 "$ROOT/repo/deploy/backup/backup.env.example" "$ROOT/backup.env"
fi
chmod 600 "$ROOT/.env" "$ROOT/backup.env"

step "스왑 2GB, swappiness 10"
# 메모리 상한 합계(약 2.9GB)가 RAM(3.8GB)에 가깝다. 순간적으로 넘칠 때 OOM으로 컨테이너가 죽는 대신 느려지게 한다.
# swappiness 10: 평소에는 거의 쓰지 않는다. Gotenberg는 compose에서 스왑을 금지한다(memswap_limit).
if ! grep -qx /swapfile <<<"$(swapon --show=NAME --noheadings)"; then
	if [[ ! -f /swapfile ]]; then
		fallocate -l 2G /swapfile
		chmod 600 /swapfile
		mkswap /swapfile >/dev/null
	fi
	swapon /swapfile
fi
grep -q '^/swapfile ' /etc/fstab || echo '/swapfile none swap sw 0 0' >>/etc/fstab
echo 'vm.swappiness=10' >/etc/sysctl.d/99-simply-slides.conf
sysctl -q --system
swapon --show

step "SSH: 비밀번호 로그인과 root 로그인 끄기 (키 로그인만)"
cat >/etc/ssh/sshd_config.d/99-simply-slides.conf <<'EOF'
PasswordAuthentication no
KbdInteractiveAuthentication no
PermitRootLogin no
EOF
sshd -t
systemctl try-reload-or-restart ssh

step "자동 보안 업데이트"
apt-get install -y -q unattended-upgrades >/dev/null
cat >/etc/apt/apt.conf.d/20auto-upgrades <<'EOF'
APT::Periodic::Update-Package-Lists "1";
APT::Periodic::Unattended-Upgrade "1";
EOF
systemctl enable --now unattended-upgrades >/dev/null
apt-config dump | grep -E 'APT::Periodic::(Update-Package-Lists|Unattended-Upgrade) '

step "배포 타이머(1분마다 새 이미지 확인), 백업 타이머(매일 04:00 KST)"
install -m 644 "$ROOT"/repo/deploy/systemd/*.service "$ROOT"/repo/deploy/systemd/*.timer /etc/systemd/system/
systemctl daemon-reload
systemctl enable --now simply-slides-deploy.timer simply-slides-backup.timer >/dev/null
systemctl list-timers 'simply-slides-*' --no-pager

cat <<EOF

== 남은 일 (사람이 한다)
1. $ROOT/.env        의 CHANGE_ME를 채운다 (sudo -u deploy nano $ROOT/.env)
2. $ROOT/backup.env  의 CHANGE_ME를 채운다 (R2 백업 버킷 전용 토큰)
3. $ROOT/certs/origin.pem, origin.key 에 Cloudflare 원본 인증서를 넣는다 (sudo, 권한 600)
4. 첫 배포: sudo -u deploy $ROOT/repo/deploy/server/deploy.sh   (이후는 타이머가 한다)
   기록 보기: journalctl -u simply-slides-deploy -n 50
5. 백업 시험: sudo -u deploy $ROOT/repo/deploy/backup/backup.sh
EOF
