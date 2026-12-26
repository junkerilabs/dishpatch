# Container image

One image serves every deployment. It is built from the [`Dockerfile`](../../Dockerfile) at the
repository root and checked in CI on every pull request by the "Build and scan container image"
job.

## What the image is

| Property | Choice |
|---|---|
| Build | Multi-stage: the Maven wrapper packages the jar on Eclipse Temurin 21 (JDK), then Spring Boot's layer tools split it into dependency, loader and application layers |
| Runtime base | `gcr.io/distroless/java21-debian13:nonroot`: a Java 21 runtime with no shell or package manager |
| User | `65532` (distroless `nonroot`); the image needs no root privileges or Linux capabilities |
| Filesystem | Only `/tmp` is written to, so the root filesystem can be read-only |
| Port | `8080` (`SERVER_PORT` overrides it) |
| JVM memory | `-XX:MaxRAMPercentage=35 -XX:MaxMetaspaceSize=192m -XX:ReservedCodeCacheSize=64m -XX:+ExitOnOutOfMemoryError`, set through `JAVA_TOOL_OPTIONS` so a host can override it |

Base images are pinned by digest. Dependabot proposes digest updates, and each one goes through
the same build and scan as any other pull request.

## Configuration

The image holds no configuration of its own beyond safe defaults. Everything environment-specific
comes from environment variables, for example `DATABASE_URL`, `DATABASE_USERNAME` and
`DATABASE_PASSWORD` for the application's login, and `DATABASE_MIGRATION_USERNAME` and
`DATABASE_MIGRATION_PASSWORD` for the schema owner that runs the migrations. The setting that chooses the API role, the worker role or both in one process
comes with the runtime role split (KAN-174); the image does not change for it.

## Stopping

The entrypoint runs Java directly, so the JVM receives the container's stop signal. It stops
accepting connections and gives in-flight requests up to `SHUTDOWN_TIMEOUT` (30s by default) to
finish, then gives running background tasks up to `SHUTDOWN_TIMEOUT` again. Give the container a
stop timeout above twice that (`docker stop -t 75`, or `stop_grace_period` in Compose), because
Docker kills the process after 10 seconds by default.

## Running it like production

```sh
docker run --rm -p 8080:8080 \
  --read-only --tmpfs /tmp:rw,noexec,nosuid,size=64m \
  --memory 512m --memory-swap 512m --cpus 0.5 \
  --cap-drop ALL --security-opt no-new-privileges \
  -e DATABASE_URL -e DATABASE_USERNAME -e DATABASE_PASSWORD \
  -e DATABASE_MIGRATION_USERNAME -e DATABASE_MIGRATION_PASSWORD \
  dishpatch:local
```

Checked on a 512 MB, half-CPU container with `deploy/compose.yaml` (December 22, all modules up to
KAN-208): the JVM picks the serial collector and a heap of about 175 MB. It starts in 60 to 80
seconds, inside the health check's 90-second start period. After 12,000 requests the live heap is
about 90 MB after each collection, the process holds about 445 MB, and the container peaks at about
490 MB while the health check's JVM runs.

Outside the heap, the application needs about 230 MB: roughly 135 MB of class metadata, 40 to 60
MB of compiled code and 45 MB of symbols. The earlier heap share of 60% (about 310 MB) would let
the process reach about 590 MB, so the kernel would kill it under load. When more modules make the
headroom too small, raise the container's memory limit before raising the heap share.

Each password hash fills 19 MiB of heap while it runs (Argon2id, KAN-189). Hashes never wait, so no
more run at once than the container has CPUs: 19 MiB on one, 38 MiB on staging's two. A burst of
sign-ins queues for the CPU instead of using more memory.

Production runs with `APP_MEMORY_LIMIT=2g` and `APP_MEMORY_RESERVATION=512m`: the host keeps 512 MB
for the app and lets it grow to 2 GB. The heap share is taken from the limit, so production gets a
heap of about 715 MB. At most the process then holds about 1.1 GB (heap, the 192 MB metaspace cap,
the 64 MB code cache, about 70 MB of symbols and other native memory, and the health check's JVM),
well inside 2 GB. Checked the same way with those two settings: healthy in about 80 seconds, about
450 MB held after 8,000 requests, a peak of about 610 MB. Staging runs with 2 CPUs and up to
4 GB on the owner's shared Linux server (`APP_CPUS=2`, `APP_MEMORY_LIMIT=4g`, owner's decision, Dec 23).

## Maven cache in CI

The build stage starts from an empty Maven home unless a `maven-home` build context is passed. CI
passes the runner's restored Maven cache (`--build-context maven-home=$HOME/.m2`), so the image
job reads dependencies and the Maven distribution from the same cache as the build job instead of
downloading them from Maven Central on every run. A build without the context, such as a local
`docker build .`, downloads as before. The image is the same either way.

## Reproducible builds

The jar's entry timestamps come from `project.build.outputTimestamp` in `pom.xml`, the base images
are pinned by digest, and the build sets `SOURCE_DATE_EPOCH` to the commit time with
`rewrite-timestamp=true`. Two builds of the same commit with no cache give the same image digest:

```sh
SOURCE_DATE_EPOCH="$(git log -1 --format=%ct)" \
  docker buildx build --output type=docker,name=dishpatch:local,rewrite-timestamp=true .
```

## Vulnerability scanning

CI builds the image as an OCI layout in the workspace and scans it with Trivy, run from its own
image pinned by digest. A high or critical vulnerability that has a fixed version available fails
the build. Every finding, whatever its severity, is kept in the `trivy-image-report` artifact of the
run (see `security-scanning.md`). Vulnerabilities with no fix yet
do not block a pull request, because nothing in the pull request can address them; base image
updates pick up fixes as they are released.

The Debian 13 distroless base was chosen over the Debian 12 one after a scan: the Debian 12 Java
image shipped an older Java 21 update and one critical and twelve high vulnerabilities with fixes
available, while the Debian 13 image had none.

Pushing the image to the registry and deploying it belong to the deploy pipeline (KAN-197).

## What the production image leaves out

The image is built with `-Dproduction`, which turns off the `api-docs-ui` Maven profile, so the
Swagger UI and its assets are not in it. The Dockerfile stops the build if any of them is still in
the extracted layers. Local runs and the tests keep the UI. On staging and production
`API_DOCS_ENABLED=false` already kept it off (KAN-289).

## Provenance, SBOM and rescans

When the deploy pipeline publishes an image, it also writes a CycloneDX SBOM of the scanned image
with the same Trivy release. It then signs two attestations against the pushed digest with
GitHub's OIDC identity: build provenance (this workflow built the image from this commit) and the
SBOM. GitHub keeps both, the image's digest doesn't change, and the SBOM also stays with the run
for 90 days. To check an image:

```
gh attestation verify oci://ghcr.io/junkerilabs/dishpatch@sha256:<digest> -R junkerilabs/dishpatch
```

The "Image rescan" workflow scans the image staging runs every day at 06:23 UTC, with the same gate
as CI. It fails when a high or critical vulnerability with a fix appears after the deploy; the fix
is a dependency or base-image update through the usual pull request (KAN-289).
