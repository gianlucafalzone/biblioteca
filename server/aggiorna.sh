#!/bin/sh
# Aggiorna il catalogo comune sul NAS: scarica da GitHub l'ultima versione e ricostruisce il container.
# Uso, via SSH:  sh /share/Container/biblioteca/server/aggiorna.sh
# Con «auto» (dal cron) ricostruisce solo se su GitHub c'è qualcosa di nuovo.
#
# Git non c'è su QTS: gira in un container usa e getta (alpine/git). Il repository è pubblico: niente token.
set -e

cd "$(dirname "$0")/.."
REPO=$PWD

git_nas() {
    docker run --rm -v "$REPO":/repo -w /repo alpine/git -c safe.directory=/repo "$@"
}

if [ "$1" = "auto" ]; then
    git_nas fetch --quiet origin main
    if [ "$(git_nas rev-parse HEAD)" = "$(git_nas rev-parse origin/main)" ]; then
        exit 0
    fi
    echo "== $(date '+%Y-%m-%d %H:%M') novità su GitHub"
fi

echo "== Scarico da GitHub"
git_nas pull --ff-only origin main

echo "== Ricostruisco e riavvio"
cd server
BUILDX_GIT_INFO=0 docker compose up -d --build
docker compose ps
echo "== Fatto: $(git_nas log -1 --format='%h %s')"
