# Deploy on one host

Status: written 2026-12-05. Section 8, added 2026-12-07, is the GitHub
Actions restart on the Oracle machine. This is the polling subset of
ARCHITECTURE section 17.1.
It is the file to run on a virtual machine, including an Oracle Cloud instance.
`docker/compose.yml` stays the local console stack. It publishes a throwaway key and
does not talk to Telegram. Do not start that file on a host.

The Mini App stays off. Long polling needs no public HTTP port. Webhook delivery,
the TLS proxy and the Mini App stay in [DEPLOY_MINIAPP.md](DEPLOY_MINIAPP.md).
WAL archiving is G11.9 and is not part of this file. The recovery point of the
backup below is one night.

This file does not tag `0.1.0`, open signup to strangers, or copy a database.

## 0. What you do

The workflow and this file are the repository side. The steps below need you.
The chat bot comes up with the Mini App off. Signup stays closed until you
set `ONBOARDING_REGIONS`.

1. In the GitHub settings of this repository, add the eight Actions secrets
   named in section 8. Copy the values from the weather-bot repository. Do
   not add the key-encryption key, the bot token, the callback keys, or the
   database password there. A run that starts before those secrets exist
   fails at login and does not start the bot.

2. On the Oracle machine, create the directories in section 2. Docker is
   already installed for the weather bot. Leave 5432 and 8080 closed.

3. Choose the database before the first app start. To start empty, write the
   files in section 3, set `ONBOARDING_REGIONS=ua`, and put the BotFather
   token in `secrets/telegram_token`. Keep a second copy of `secrets/kek`
   offline. To keep existing rows, use that database's key, the same bot
   token, and the same callback key. Copy `compose.production.yml` into the
   app directory, create an empty file named `hold` there, restore as in
   section 5, then delete `hold`.

4. Run `Docker Image CI` from the Actions tab only after step 3. It publishes
   the image and restarts the host. The first build can take hours. A fixed
   high or critical image finding stops the publish. While `hold` exists the
   run starts Postgres only.

5. On the machine, `curl -fsS http://127.0.0.1:8080/readyz` must answer 200.
   Then send `/start` in the bot. The next night, run section 6 and copy the
   backup off the machine.

The Mini App files are in the image and are not served. A public name, the
certificate, and the BotFather menu are
[DEPLOY_MINIAPP.md](DEPLOY_MINIAPP.md), after this chat deploy.

## 1. The machine

Use the Oracle Cloud machine that already runs the weather bot. Do not create
a second one. The size this file was written for is one ARM virtual machine
in an EU region, `VM.Standard.A1.Flex`: 2 OCPU and 8 GB of memory, Ubuntu
24.04 for `aarch64`, encrypted disk. 8 GB is for an image build on the
machine. The running process keeps a 256 MB heap. A 4 GB shape can build
only with the swap file below, and that build is slow.

Open SSH for yourself. Do not open 5432 or 8080 in the cloud security list.
The health port is published only on the machine's loopback.

Install Docker Engine on that machine. GitHub Actions can publish both
`linux/amd64` and `linux/arm64/v8` and restart this file there (section 8).
Building on the machine remains the fallback when that build does not finish.
`uname -m` must print `aarch64`. The Dockerfile has no `amd64` pin. On
2026-12-05 the base images `postgres:18-alpine`, `node:22-alpine`,
`rust:1.100.0-alpine`,
`eclipse-temurin:25-jdk-alpine` and `eclipse-temurin:25-jre-alpine` each
published `linux/arm64/v8`. Docker pulls that variant when the daemon is ARM.
The Alpine build uses Mill's JVM launcher, because Alpine has no glibc, so the
same file builds on both CPUs. resvg is compiled from the pinned source tarball
inside the image. `scripts/fetch-resvg.sh` is the x86_64 test binary and is not
used here.

Do not `docker save` an image on an `x86_64` machine and `docker load` it on
this one. The container exits at once with `exec format error`.

A 4 GB machine needs swap before the build:

```sh
sudo fallocate -l 8G /swapfile
sudo chmod 600 /swapfile
sudo mkswap /swapfile
sudo swapon /swapfile
```

## 2. Once, on the machine

The directory the workflow restarts is
`$HOME/docker-deployments/apps/bots/telegram/dosegram`.

```sh
sudo install -d -o 10001 -g 10001 -m 700 /srv/dosegram/state
install -d -m 700 "$HOME/docker-deployments/apps/bots/telegram/dosegram"
install -d -m 700 "$HOME/docker-deployments/apps/bots/telegram/dosegram/secrets"
```

Write `production.env` in that directory from `docker/production.env.example`.
Set `TELEGRAM_BOT_ID` and `TELEGRAM_ALLOWED_USER_IDS` to the real numbers.
Leave `ONBOARDING_REGIONS` empty when you restore an existing database. Set
it to `ua` only when this host must create your account. An empty value turns
every new person away. Leave `DOSEGRAM_IMAGE` unset.

## 3. Secret files

One line, no quotes. Mode 600. The password line in `database_url` is the same
text as `db_password`. Run this in the app directory from section 2. From a
git checkout, `cd docker` first.

```sh
umask 077
openssl rand -hex 24 > secrets/db_password
pass="$(tr -d '\n' < secrets/db_password)"
printf 'jdbc:postgresql://postgres:5432/dosegram?user=dosegram&password=%s\n' "$pass" \
  > secrets/database_url
unset pass
openssl rand -base64 32 | tr '+/' '-_' | tr -d '\n=' | sed 's/^/0:/' \
  > secrets/callback_keys
printf '\n' >> secrets/callback_keys
openssl rand -base64 32 | tr -d '\n' | sed 's/^/kek-2026:/' > secrets/kek
printf '\n' >> secrets/kek
```

Put the bot token from BotFather into `secrets/telegram_token`, one line.

Keep the key-encryption key. A later start with a different `kek` file cannot
read rows this key sealed. Store a second copy offline, not in the database
volume and not next to the backups. To keep an existing database, use that
database's key here instead of generating a new one, and use the same bot token
and the same callback key if buttons already in the chat must still answer.

## 4. Start

On the Oracle host, section 8 starts the app. Use this only from a checkout
of `main`, after section 3 was run from `docker/`, when the published build
does not finish.

```sh
docker compose -f docker/compose.production.yml --env-file docker/production.env config --quiet
docker compose -f docker/compose.production.yml --env-file docker/production.env up -d --build --wait
curl -fsS http://127.0.0.1:8080/readyz
```

`/readyz` answers 200 with `"database":"up"` and `"outbox_pending":0`.
The first start applies the migrations. The app listens for health on
`0.0.0.0` inside the container so the published loopback port can reach it.
Nothing else is published.

## 5. Bring an existing database

Do this before the first app start, from the app directory, while the file
`hold` exists. Start Postgres alone and restore with the same key-encryption
key the dump was sealed with.

```sh
docker compose --env-file production.env -f compose.production.yml up -d --no-build postgres
docker exec -i dosegram-postgres-1 pg_restore --username=dosegram --dbname=dosegram --no-owner --exit-on-error \
  < /path/to/the.dump
```

Delete `hold`, then run the workflow in section 8. From a checkout the same
restore uses `docker/compose.production.yml` and `docker/production.env`, and
section 4 starts the app.

A new key, or a start on an empty volume, begins a new account and keeps none
of the old rows. The local volume `dosegram-live-pgdata` is not moved by this
file.

## 6. Each night

Make the backup key on a different machine. Copy only the public half to the
host. The private half stays offline. [OPERATIONS.md](OPERATIONS.md) section 4
is the procedure. The container name of this file is `dosegram-postgres-1`.

```sh
BACKUP_DIR=/srv/dosegram/backups \
BACKUP_GPG_RECIPIENT_FILE=/srv/dosegram/dosegram-backup.pub.asc \
PG_CONTAINER=dosegram-postgres-1 PGUSER=dosegram PGDATABASE=dosegram \
scripts/backup.sh
```

Copy `/srv/dosegram/backups` off the machine after each run. A disk on this
machine is not a second copy. Then run [OPERATIONS.md](OPERATIONS.md) section 5
on another machine. A backup that has never been restored is not proven.

## 7. Stop and roll back

From the app directory:

```sh
docker compose --env-file production.env -f compose.production.yml stop
```

A checkout uses `docker/compose.production.yml` and `docker/production.env`.

`down -v` deletes the database volume. Do not use it to stop the bot.
A rollback of a host build is the previous image tag `dosegram:host` and the
same key file. A published image rolls back by the commit tag in section 8.
Schema changes after the freeze only add, so the previous image starts against
the new schema. Restoring an older dump is a separate decision and replaces
rows written after that dump.

## 8. GitHub Actions

Added 2026-12-07. This is the same shape as the weather bot on this Oracle
Cloud machine: Actions builds the image, copies this compose file, and
restarts the container over SSH. The directory is
`docker-deployments/apps/bots/telegram/dosegram` under the SSH user's home,
beside the weather bot directory.

The workflow is `.github/workflows/docker-ci.yml`. It runs after the workflow
named `CI` succeeds on `main`, and from the Actions tab. It does not run the
Mill tests again. It publishes `<Docker Hub user>/dosegram:latest` and
`:<commit>` for `linux/amd64` and `linux/arm64/v8`. Trivy scans the amd64
image first. A fixed high or critical finding stops the push, so the machine
is not restarted. The machine pulls the arm64 variant. The first published build compiles Scala and Rust under QEMU
and can take hours. The job stops at 6 hours. A manual run from the Actions
tab builds the current `main` tip and does not wait for `CI`.

The Mini App is built into that image. The compose file keeps
`MINIAPP_ENABLED` false, so the process does not serve those files. DNS, the
certificate and BotFather stay in [DEPLOY_MINIAPP.md](DEPLOY_MINIAPP.md).
The workflow does not set `ONBOARDING_REGIONS`. An empty value still turns a
new signup away. A file named `hold` in the app directory makes that run
start Postgres only, so a restore can finish before the app migrates an
empty database. Delete `hold`, then run the workflow again.

Create these once, in that directory, before the first successful restart.
The workflow never writes them. A missing file stops the restart before
`compose up`.

```sh
install -d -m 700 secrets
```

Copy `docker/production.env.example` to `production.env` in that directory
and fill the two ids. Copy the five secret files from section 3 into
`secrets/`. `DOSEGRAM_STATE_DIR` stays `/srv/dosegram/state` from section 2.
Leave `DOSEGRAM_IMAGE` unset in the env file. The workflow exports the commit
tag for that one restart.

Copy these Actions secrets from the weather bot repository. Do not add the
key-encryption key, the bot token, the callback keys or the database password
as Actions secrets.

- `DOCKERHUB_USERNAME`
- `DOCKERHUB_PASSWORD`
- `SSH_HOST`
- `SSH_USERNAME`
- `SSH_KEY`
- `SSH_PORT`
- `TELEGRAM_NOTIFY_CHAT`
- `TELEGRAM_NOTIFY_TOKEN`

The restart pulls the commit tag and runs `docker compose --env-file
production.env -f compose.production.yml up -d --no-build`. Then it asks
`http://127.0.0.1:8080/readyz` for up to four minutes. It prunes dangling
images only. It does not delete volumes and it does not run `down -v`.

To roll back while that tag is still on Docker Hub:

```sh
cd "$HOME/docker-deployments/apps/bots/telegram/dosegram"
DOSEGRAM_IMAGE=<dockerhub-user>/dosegram:<commit> \
  docker compose --env-file production.env -f compose.production.yml up -d --no-build
```

The first Actions run can publish an image before these files exist. That run
fails at the file check and does not start Postgres. The workflow does not
restore a database. Section 5 still applies, before the first app start, with
the same key.
