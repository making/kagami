# Transparent Publisher Proxy

Design for a write-side mirror that accepts Maven Central deployments from CI and forwards
them to the Sonatype Central Portal.

## Summary

Kagami currently mirrors reads: it serves Maven, npm and PyPI artifacts from upstream
repositories and caches them. This design adds a write path for Maven Central so that a
client deploys to Kagami instead of to `central.sonatype.com`.

The proxy is transparent to `central-publishing-maven-plugin`. A project changes only
`centralBaseUrl`; the plugin still builds the bundle, uploads it, polls the deployment
status and, with `autoPublish`, publishes it. Kagami accepts the bundle, persists it,
queues it, and performs the actual Central Portal upload with server-side credentials,
applying rate limiting and retrying `429` and `503` responses.

## Motivation

Hosted CI runners share egress addresses. When the aggregate traffic from that shared
address exceeds the limits described in the Central FAQ, uploads fail with `429 Too Many
Requests`. The plugin does not retry: an HTTP error becomes an exception and the build
fails.

Routing deployments through a long-running server with a stable egress address and a
single, paced upload queue removes the shared-address variance and absorbs transient
throttling without failing the build.

## Goals

- Accept deployments from `central-publishing-maven-plugin` without client-side protocol
  changes beyond `centralBaseUrl`.
- Decouple CI from Central's rate limit: accept and persist a bundle before the upstream
  upload succeeds.
- Retry `429` and `503` automatically with pacing and backoff. Do not retry other errors.
- Let a newer deployment supersede an older one that is still queued or retrying, keyed
  by GAV ("last write wins").
- Keep Central credentials on the server. CI authenticates with a Kagami token scoped to
  a repository and an allowed namespace.

## Non-Goals

- Publishing to Maven Central through the legacy OSSRH staging repository with per-file
  HTTP `PUT` for releases. The bundle flow accepts the bundle produced by the plugin, not
  individual release artifacts. SNAPSHOT versions are the exception and use a separate
  passthrough described below.
- Replacing Central's validation. Kagami forwards validation errors; it does not
  reimplement the rules.
- Overwriting a GAV that Central has already published. Central artifacts are immutable.

## Design Overview

```
  CI (central-publishing-maven-plugin)
      |
      |  POST /api/v1/publisher/upload   (multipart bundle)
      v
  +-------------------+      persist       +-------------------+
  | Ingress controller| -----------------> | Bundle storage    |
  +-------------------+                    +-------------------+
      |  201 <job id>                              ^
      v                                            |
  +-------------------+     dequeue         +-------------------+
  | Durable job queue | ------------------> | Egress worker     |
  +-------------------+                     +-------------------+
      ^                                            |
      |  status / published / publish              | paced request
      |                                            v
  CI -------------------------------------> Central Portal API
```

The ingress accepts a bundle and returns a Kagami job id immediately. The worker owns all
communication with Central. The client polls the job id through the same status endpoint
it would use against Central.

## Plugin Protocol Compatibility

The plugin builds every URL from `centralBaseUrl` (default
`https://central.sonatype.com`). See `PublisherConstants` and `PublisherHttpClient` in the
plugin source.

### Endpoints

| Path | Method | Request | Response Kagami must produce |
| --- | --- | --- | --- |
| `/api/v1/publisher/upload` | POST | multipart, part name `bundle`, query `name`, `publishingType` | `201`, `text/plain`, body is the job id |
| `/api/v1/publisher/status` | POST | query `id` | `200`, JSON deployment status |
| `/api/v1/publisher/published` | GET | query `namespace`, `name`, `version`, `orgId`, `userId` | `200`, `{"published": true|false}` |
| `/api/v1/publisher/deployment/{id}` | POST | path id | `204` |
| `/api/v1/publisher/deployment/{id}` | DELETE | path id | `204` |

The status body uses Central's field names:

```json
{
  "deploymentId": "...",
  "deploymentName": "Deployment",
  "deploymentState": "VALIDATED",
  "purls": ["pkg:maven/com.example/example@1.0.0"],
  "errors": {},
  "warnings": []
}
```

The plugin reads `deploymentState` as one of `PENDING`, `VALIDATING`, `VALIDATED`,
`PUBLISHING`, `PUBLISHED`, `FAILED`. A `FAILED` response must include `errors` as a map
from category to a list of messages. Unknown JSON properties are ignored by the plugin, so
Kagami may add fields.

### Authentication

The plugin sends:

```
Authorization: UserToken base64(<principal>:<credential>)
```

and appends `orgId` and `userId` query parameters to every request.

Kagami accepts the `UserToken` scheme and resolves `<principal>` and `<credential>` as a
Kagami write token. The `orgId` and `userId` parameters are validated against the token's
repository binding or ignored; they are not forwarded to Central. The real Central user
token is configured on Kagami and never leaves the server.

### Client configuration

```xml
<plugin>
  <groupId>org.sonatype.central</groupId>
  <artifactId>central-publishing-maven-plugin</artifactId>
  <version>...</version>
  <extensions>true</extensions>
  <configuration>
    <centralBaseUrl>https://kagami.example.com</centralBaseUrl>
    <centralSnapshotsUrl>https://kagami.example.com/api/v1/publisher/snapshots</centralSnapshotsUrl>
    <publishingServerId>kagami</publishingServerId>
    <!-- CI exits after Kagami accepts the bundle; publishing continues server side -->
    <waitUntil>uploaded</waitUntil>
  </configuration>
</plugin>
```

The `settings.xml` server entry holds the Kagami token, not the Central token:

```xml
<server>
  <id>kagami</id>
  <username>ci</username>
  <password>${env.KAGAMI_PUBLISH_TOKEN}</password>
</server>
```

`waitUntil=uploaded` makes the plugin return as soon as the state is `PENDING` or
`VALIDATING`. Kagami reports `PENDING` for a queued job, so a build does not block while
the upstream is throttled. If `waitUntil` stays at its default `VALIDATED`, the plugin
polls for up to `waitMaxTime` (default 1800 seconds) and fails the build on timeout even
though Kagami keeps retrying.

### Snapshot deployments

`central-publishing-maven-plugin` does not use the bundle flow for `-SNAPSHOT` versions.
It runs a normal Maven deploy: HTTP `PUT` of jars, poms, checksums, signatures and
`maven-metadata.xml` to `centralSnapshotsUrl` (default
`https://central.sonatype.com/repository/maven-snapshots/`) with the credentials of
`publishingServerId`. When that server id points at Kagami, these requests would go to
Central with the Kagami token and fail.

Pointing `centralSnapshotsUrl` at Kagami routes them through this endpoint:

| Path | Methods | Purpose |
| --- | --- | --- |
| `/api/v1/publisher/snapshots/{path}` | `GET`, `HEAD`, `PUT` | Maven repository path, e.g. `com/example/demo/1.0.0-SNAPSHOT/demo-1.0.0-20260101.120000-1.jar` |
| `/api/v1/publisher/snapshots` | `GET`, `HEAD`, `PUT` | Same passthrough with an empty repository path, which is rejected with `400` |

The request method, body and `Content-Type` are preserved, and the body is streamed to
the upstream. Kagami authenticates to the upstream with HTTP Basic
`base64(username + ":" + token)` from the target, never with the client's
`Authorization` header. Validation happens before any upstream request:

- The path must be `<group path>/<artifact>/<version>/<file>` with a version ending in
  `-SNAPSHOT`, or artifact level `<group path>/<artifact>/maven-metadata.xml` (and its
  checksums). A non-SNAPSHOT version is rejected with `400` because releases use the
  bundle flow.
- `..`, empty segments and backslashes are rejected with `400`.
- The target's `allowed-namespaces` and, for a JWT with a `kagami:namespaces` claim, the
  token's namespaces are enforced with `403`.
- No target configured returns `404`.

The upstream status is passed through unchanged; response bodies of `GET` are streamed
back with `Content-Type`, `Content-Length`, `Content-Encoding`, `ETag` and
`Last-Modified`, while `Set-Cookie` and hop-by-hop headers are dropped. `GET` and `PUT`
forward the upstream body; `HEAD` returns headers only. A network error to the upstream
returns `502`.

Maven Resolver probes the optional `/.meta/prefixes.txt` index when it reads metadata.
Kagami answers that probe with `404` for `GET` and `HEAD` without calling the upstream.
The index only maps group prefixes to repositories, which a single upstream does not
need, and Resolver treats `404` as "absent", so the probe stays silent. Forwarding it
instead returned the upstream's `403` and logged a warning on every build.

Snapshots are not stored locally. There is no queue, retry or rate limiting for this
passthrough yet; those apply to the bundle flow only.

## Job Model

Each accepted bundle becomes a durable job.

```java
record PublishJob(
    String id,              // synthetic id returned to the client
    long sequence,          // commit order, used as the fencing token
    State state,
    String bundleSha256,
    Set<Gav> gavs,
    String centralDeploymentId, // set after the upstream upload succeeds
    int attempts,
    String lastError) {}

enum State {
    QUEUED, UPLOADING, UPLOADED, VALIDATING,
    VALIDATED, PUBLISHING, PUBLISHED, FAILED, SUPERSEDED
}
```

GAVs are extracted from the zip entry paths, which follow the standard layout
`<group path>/<artifactId>/<version>/<files>`. The plugin does not add a manifest. The GAV
is `group:artifact:version` and includes the version: a different version is a different
deployment and is not superseded.

### State mapping to the plugin

| Kagami state | Reported `deploymentState` |
| --- | --- |
| `QUEUED` | `PENDING` |
| `UPLOADING`, `UPLOADED` | `PENDING` |
| `VALIDATING` (upstream validation) | `VALIDATING` |
| `VALIDATED` | `VALIDATED` |
| `PUBLISHING` | `PUBLISHING` |
| `PUBLISHED` | `PUBLISHED` |
| `FAILED`, `SUPERSEDED` | `FAILED` with `errors` |

A `SUPERSEDED` job reports:

```json
{"deploymentState": "FAILED",
 "errors": {"superseded": ["superseded by <new job id>"]}}
```

This makes the older CI run fail and the newer run succeed, which is the observable
meaning of "last write wins".

The legal transitions are defined once, in `PublishStateMachine`, and the handlers only
report events (`UPLOAD_STARTED`, `VALIDATION_SUCCEEDED`, `PUBLISH_STARTED`, ...). The
upstream `deploymentState` is decoded into `CentralDeploymentState`, and both the
upstream-state-to-event mapping and the state-to-next-action mapping (`UPLOAD`,
`POLL_VALIDATION`, `PUBLISH_IF_AUTO`, `PUBLISH`, `NONE`) live in the same class. State
categories (terminal, occupies coordinates, supersedable, publishable, deletable) also
live there, so acceptance and the job store never compare states directly. The tables are
the complete specification and are tested directly, so a handler cannot introduce an
undeclared state change or dispatch.

## Acceptance Algorithm

1. Persist the bundle, compute its SHA-256, and extract the GAV set.
2. If a non-terminal or published job with the same SHA-256 exists, return its id. An
   identical retry is idempotent and does not supersede anything.
3. Allocate a monotonic sequence number atomically.
4. For every GAV in the new bundle, read the current owner (`GAV -> job id`):
   - Owner in `QUEUED`, `UPLOADING`, `UPLOADED`, `VALIDATING`, `VALIDATED`: mark the owner
     `SUPERSEDED` and record the new job as the owner.
   - Owner `PUBLISHED`: the GAV cannot be overwritten. If the bundle hash matches, return
     the published job as a success. Otherwise reject the upload with `409`.
   - Owner `PUBLISHING`: the publish call has already started. The older job wins; reject
     the new upload with `409`.
5. Store the job and enqueue it.

## Supersede Semantics

### Fencing

The GAV owner map is the fencing mechanism. The worker checks, before and after every
external call, that it still owns every GAV in its bundle. A mismatch means a newer job
has taken over; the worker stops without further requests.

This also handles supersede during a `429`/`503` backoff: the worker wakes, sees that it
no longer owns the GAV, marks itself `SUPERSEDED`, and exits. No retry is wasted.

### Cancelling an in-flight upload

An HTTP upload that has already been sent cannot be cancelled reliably. The worker does
one of the following after it returns:

- If the upstream upload returns an error, discard the result.
- If the upstream upload returns a deployment id, it is recorded, then the fencing check
  runs again. If the job was superseded meanwhile:
  - `PENDING`, `VALIDATING`, `VALIDATED` or `FAILED`: delete the deployment through
    `DELETE /api/v1/publisher/deployment/{id}`. Central permits deletion in `VALIDATED`
    and `FAILED`.
  - `PUBLISHING` or `PUBLISHED`: too late; the newer job fails with a conflict.

### The commit point

`POST /api/v1/publisher/deployment/{id}` is the point of no return. Publish calls are
serialized per GAV set. The worker re-checks ownership immediately before the call; a
superseded job never reaches it. A race that passes the check and loses afterwards is
reported as a conflict, not silently ignored. The guarantee is therefore:

> Last write wins for any deployment that has not yet been published to Central.

### Partial overlap

A bundle may contain several GAVs. If an older bundle `{g1, g2}` is superseded by a newer
bundle `{g2}`, superseding the whole older job would silently drop `g1`.

Supersede only when the new bundle's GAV set is a superset of the older job's set.
Partial overlap is rejected with `409` before anything is uploaded, so Central does not
accumulate failed deployments. This matches the retry and re-release cases while keeping
the outcome predictable.

## Upstream Retry and Rate Limiting

- **One global token bucket per target.** The IP-based limit is shared by every client, so
  the proxy paces all uploads through one bucket rather than treating clients separately.
- **Adaptive rate (AIMD).** The threshold is unpublished. Increase the rate slowly on
  sustained success and halve it on `429`. After a `429`, hold a cooldown before the next
  attempt.
- **Backoff.** Retry only `429` and `503`, with exponential backoff and full jitter. Honor
  `Retry-After` when present, but do not depend on it; Central does not document the
  header. Start in the range of tens of seconds and cap high enough for long blocks.
- **Do not retry aggressively.** Sonatype states that more retries make the problem
  worse. The queue, not a tight retry loop, is what absorbs a block.
- **Permanent errors.** Any other `4xx` is terminal, and so is any `5xx` other than
  `503`. `SUPERSEDED` and validation failures are not retried.

## Idempotency

- The bundle SHA-256 is the idempotency key. A repeated upload of the same bundle returns
  the existing job.
- Concurrent identical uploads are coalesced: one job, one upstream upload.
- After an ambiguous failure (the request timed out but Central may have accepted it), the
  worker records the deployment id if one was returned. If none was returned, it
  re-uploads; Central rejects a duplicate GAV, and the resulting failed deployment is
  deleted. The `/published` endpoint is used to reconcile before declaring a conflict.
- A hash that previously failed permanently is not restarted automatically. A new attempt
  requires a new bundle hash or an explicit force option. This is intentional: retrying
  an unchanged bundle reproduces the same failure and consumes upstream quota.

## Persistence

- The bundle lives in the existing `StorageService` (local or S3) under a staging prefix,
  outside the readable artifact namespace. Published and superseded bundles are deleted
  immediately. Failed bundles are kept for 7 days for inspection, then purged.
- Jobs, the GAV owner map, and the synthetic-id to Central-deployment-id mapping are
  persisted. Status queries and fencing must survive a restart.
- A single instance can persist jobs as objects and rebuild the in-memory index on
  startup. Multiple instances need a shared store with atomic sequence allocation and
  compare-and-set on the owner map; S3 conditional writes are not sufficient on their
  own, so a small database or a lease object is required.

## Security

- Central's user token is stored in Kagami's configuration or secret store, one per
  publish target.
- CI authenticates with a Kagami token carrying the `artifacts:publish` scope. When the
  token has a `kagami:namespaces` claim, every uploaded coordinate must fall inside one
  of its group ID prefixes; the target's `allowed-namespaces` applies to every token.
- Optional: gate uploads on the existing Cosign verification so that only signed bundles
  are accepted.
- Bundle size limits and a quarantine area apply before any upstream request.

## Observability

Administrators holding `artifacts:admin` can open the read-only status page at
`/admin/publisher`. It refreshes every 5 seconds through `/app/admin/publisher`, and a
Refresh button reloads it on demand. It shows:

- whether a publisher target is configured and which target receives uploads;
- queue depth and the age of the oldest queued job;
- the number of jobs in each state;
- `429` and `503` counts since startup;
- the current adaptive rate per target and the wait until the next permit;
- the SNAPSHOT passthrough counters: accepted uploads, the last upload time and failed
  upstream uploads;
- the latest 100 jobs, newest first, with their short id, state, target, GAVs, attempts,
  last error and last update time.

SNAPSHOT deploys never become jobs: the passthrough streams each `PUT` upstream, so only
the counters above show them. The page only reads the job store, the worker queue, the
rate limiters and the counters, so it does not consume a rate-limit permit or change a
job.

A notification or webhook on terminal `FAILED` is not implemented yet.

## Configuration Sketch

```yaml
kagami:
  publish:
    targets:
      central:
        base-url: https://central.sonatype.com
        username: ${CENTRAL_USERNAME}
        token: ${CENTRAL_TOKEN}
        snapshots-url: https://central.sonatype.com/repository/maven-snapshots/
        allowed-namespaces: [com.example]
        rate:
          permits-per-minute: 10
          burst: 2
        retry:
          max-attempts: 20
          initial-delay: 30s
          max-delay: 30m
        auto-publish: true
        supersede: superset-only
        retention:
          failed-bundles: 7d
```

## Failure Modes

| Situation | Result |
| --- | --- |
| Upstream returns `429` or `503` | Job stays queued, backs off, retries |
| Upstream returns another `4xx` | Job `FAILED`, error returned to the client |
| Same bundle uploaded again | Existing job returned |
| Same GAV, new bundle, older job not published | Older job `SUPERSEDED`, newer job proceeds |
| Same GAV already published | `409` unless the bundle hash is identical |
| Partial GAV overlap with an active job | `409` |
| Process restart while queued | Job resumes from the persisted state |
| Status polled after supersede | `FAILED` with `superseded` error |

## Implementation Plan

The first delivery targets a single Kagami instance. The job store is written behind an
interface so that a shared store can replace the in-process one later.

1. Configuration and bundle intake: `KagamiProperties.Publish` (targets, credentials,
   rate, retry, retention), bundle persistence through `StorageService`, and GAV
   extraction from zip entries.
2. Protocol endpoints: upload, status, published, publish and delete under
   `/api/v1/publisher/**`, returning the synthetic job id and mapping states.
3. Durable job store: job records, the GAV owner map, and the synthetic-id to Central-id
   mapping, rebuilt from storage on startup.
4. Egress worker: a `RestClient` based Central client, upload, status polling and
   publishing, tested against a mock upstream.
5. Rate limiting and retry: a global token bucket with AIMD, backoff with jitter, and an
   injectable clock so tests assert attempts and intervals without waiting.
6. Supersede: sequence allocation, fencing checks around every external call, and
   cleanup of superseded deployments.
7. Security: Kagami write tokens for `/api/v1/publisher/**`, repository and namespace
   binding, and optional Cosign gating.
8. End-to-end test with `central-publishing-maven-plugin` pointed at Kagami and a mock
   Central.

Suggested package: a new `am.ik.kagami.publish` feature package containing the
controller, job store, worker, Central client, bundle inspector and rate limiter. The
existing `StorageService` and security/token infrastructure are reused.

## Testing Strategy

- Contract tests for the plugin's HTTP shapes: multipart upload, `201` plain-text id,
  status JSON, `published` JSON, and the `UserToken` header.
- Unit tests for GAV extraction from bundle paths.
- State machine tests for supersede and fencing, including supersede during backoff and
  deletion of an uploaded but unpublished deployment.
- Integration tests with a mock Central server that returns `429` with and without
  `Retry-After`, `503`, and permanent errors, asserting attempt counts and intervals via a
  controllable clock rather than wall-clock timing.
- An end-to-end test running a real Maven project with `central-publishing-maven-plugin`
  pointed at Kagami and a mock upstream.

## Decisions

- Supersede is superset-only. Partial GAV overlap is rejected with `409`.
- Non-`503` `5xx` responses are terminal, as are all `4xx` other than `429`.
- A bundle hash that previously failed permanently is not retried automatically; a new
  hash or an explicit force request starts a new job.
- Published and superseded bundles are deleted immediately. Failed bundles are retained
  for 7 days.

## Assumption to Verify

The primary assumption is that the observed deploy `429` is enforced per egress address
or shared network, as described in the Central FAQ. The design uses one paced bucket per
target because every proxied client shares Kagami's egress address.

If the limit turns out to be per organization, pooling all clients behind one Central
credential can make the quota tighter rather than looser. In that case the bucket key
must stay per target but the queue must also throttle on the organization's publish
quota, and the value of the proxy is limited to the async queue and retries. Verify the
scope from the `429` response headers and Central support before relying on the proxy to
remove the limit.
