# Thomas' Hub — API

[![Version](https://img.shields.io/github/v/tag/Thomas-Hoang-04/thomas-registry-be?label=version)](https://github.com/Thomas-Hoang-04/thomas-registry-be/tags)
[![SemVer 2.0.0](https://img.shields.io/badge/semver-2.0.0-blue)](https://semver.org/spec/v2.0.0.html)

This is the API behind Thomas' Hub, a web UI for a private Docker registry. It is a small Ktor service that keeps an index of the registry, signs people in, and issues the tokens that `docker login` uses. Every night it also checks images for vulnerabilities and applies the cleanup rules.

The service has no dependency injection framework and no database server. `Main.kt` creates every object, so you can read all the wiring in one file, and the data is in one SQLite file. Three replicas share that file. One of them leads and does the background work, and another takes over if the leader stops.

## Tech stack

<p>
  <a href="https://kotlinlang.org/"><img alt="Kotlin" src="https://img.shields.io/badge/-Kotlin-7F52FF?logo=kotlin&logoColor=white"></a>
  <a href="https://ktor.io/"><img alt="Ktor" src="https://img.shields.io/badge/-Ktor-087CFA?logo=ktor&logoColor=white"></a>
  <a href="https://openjdk.org/"><img alt="Java 21" src="https://img.shields.io/badge/-Java%2021-ED8B00?logo=openjdk&logoColor=white"></a>
  <a href="https://www.sqlite.org/"><img alt="SQLite" src="https://img.shields.io/badge/-SQLite-003B57?logo=sqlite&logoColor=white"></a>
  <a href="https://www.jetbrains.com/exposed/"><img alt="Exposed" src="https://img.shields.io/badge/-Exposed-000000?logo=jetbrains&logoColor=white"></a>
  <a href="https://trivy.dev/"><img alt="Trivy" src="https://img.shields.io/badge/-Trivy-1904DA?logo=trivy&logoColor=white"></a>
  <a href="https://gradle.org/"><img alt="Gradle" src="https://img.shields.io/badge/-Gradle-02303A?logo=gradle&logoColor=white"></a>
  <a href="https://junit.org/"><img alt="JUnit 5" src="https://img.shields.io/badge/-JUnit%205-25A162?logo=junit5&logoColor=white"></a>
  <a href="https://www.docker.com/"><img alt="Docker" src="https://img.shields.io/badge/-Docker-2496ED?logo=docker&logoColor=white"></a>
</p>

## The system

Thomas' Hub has three repositories:

| Repository | What it contains |
| --- | --- |
| [thomas-registry](https://github.com/Thomas-Hoang-04/thomas-registry) | Documentation, release workflow, and both projects as submodules |
| **thomas-registry-be** (this repo) | The API, which runs as the `hub-api` service |
| [thomas-registry-web](https://github.com/Thomas-Hoang-04/thomas-registry-web) | The web UI, which runs as the `hub-web` service |

## How it is built

- **Index:** the registry reports each push and pull to the API, which updates the index. A full sync every 15 minutes finds anything that was missed.
- **Leader:** the replicas compete for a lock on a file. The replica that holds the lock runs the syncs, the security checks, and the nightly cleanup.
- **Registry tokens:** the registry trusts tokens that this service signs. The service decides what each person, access token, or System account can pull or push.
- **Security checks:** the service runs the Trivy client as a separate process, one image at a time. If a check is interrupted, it runs again.
- **API contract:** the route tests save real responses as JSON files, and the web UI tests its sample data against them.

## API

The API listens on port 8080. The registry sends its events to port 8081.

| Area | Routes | Use |
| --- | --- | --- |
| Sign-in | `/api/auth/…` | Passwords, passkeys, MFA, and sessions |
| Repositories | `/api/overview`, `/api/repos`, `/api/images` | Totals, tags, platforms, and build steps |
| Deletes | `DELETE /api/tags/…`, `DELETE /api/images/…` | Remove a tag, or an image with all its tags |
| Security checks | `/api/scans` | Results, the queue, and new checks |
| Tag cleanup | `/api/retention`, `/api/retention-preview`, `/api/system/retention-run` | Rules, previews, and manual runs |
| Activity | `/api/activity` | Pushes, pulls, deletes, and cleanups |
| READMEs | `/api/readme`, `/api/readme-images` | The README of a repository and its images |
| Accounts | `/api/accounts`, `/api/system-accounts` | People and machines, for admins only |
| Access tokens | `/api/tokens` | Personal tokens for `docker login` |
| Registry tokens | `/api/registry/token` | The token server for Docker clients |
| Status | `/api/system/health`, `/api/system/sync` | Health, and a manual sync |
| Events | `POST /events` on port 8081 | Events from the registry |

For parameters, responses, and error codes, see [API in the design document](https://github.com/Thomas-Hoang-04/thomas-registry/blob/main/docs/Thomas'%20Hub%20design.md#api).

## Build and test

You need JDK 21 and Docker. One test starts a real `registry:3` container.

1. Clone the parent repository. The tests write their JSON files to its `contract/` folder:

   ```bash
   git clone --recurse-submodules https://github.com/Thomas-Hoang-04/thomas-registry.git
   ```

2. Run the linter and the tests:

   ```bash
   cd thomas-registry/hub-be
   ./gradlew lintKotlin test
   ```

3. In the same folder, build the JAR files. The build puts them in `build/libs/`:

   ```bash
   ./gradlew clean build
   ```

Each Gradle command ends with `BUILD SUCCESSFUL`.

## Settings

The service reads every setting from an environment variable. If a variable is missing, the service does not start, and the log shows `Missing env var` and the name.

For the full list, see the [API image instructions](https://github.com/Thomas-Hoang-04/thomas-registry/blob/main/docs/hub-readmes/api.md#settings).

## Project structure

```text
src/main/kotlin/hub/
├── Main.kt        # creates every object and starts both ports
├── Config.kt      # reads the environment variables
├── Leader.kt      # keeps one replica in charge of background work
├── SharedLock.kt  # a file lock that all replicas share
├── Workers.kt     # repeated and nightly jobs
├── accounts/      # people, System accounts, and the htpasswd file
├── auth/          # passwords, passkeys, MFA, and sessions
├── catalog/       # repositories, images, and the Overview page
├── db/            # SQLite connection, tables, and migrations
├── deletion/      # deletes and the rules for who can delete
├── events/        # events from the registry, and the activity log
├── http/          # server setup and error responses
├── readme/        # READMEs and their images
├── registry/      # the client for the registry
├── retention/     # tag cleanup rules
├── scanning/      # security checks with Trivy
├── sync/          # the index and its queue
├── system/        # health, storage cleanup status, and manual sync
└── tokens/        # registry tokens and access tokens
```

---

_**Created by Minh Hai Hoang. December 2026**_
