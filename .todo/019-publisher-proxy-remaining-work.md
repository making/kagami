# Publisher proxy: observability, shared store and plugin E2E

Difficulty: Medium

The transparent publisher proxy (`am.ik.kagami.publish`) implements bundle intake, the
`/api/v1/publisher/**` protocol, persistence, rate limiting, retry, supersede and the
egress worker. These items from `docs/publisher-proxy.md` remain:

- A notification or webhook on terminal `FAILED`. The metrics and web UI part is done:
  the administration page at `/admin/publisher` shows queue depth and age, `429`/`503`
  counts, the adaptive rate, jobs per state and the last error per job.
- Shared job store for multiple Kagami instances: atomic sequence allocation and
  compare-and-set on the coordinate owner map. The current store is in-process with JSON
  persistence and targets a single instance.
- End-to-end test running a real Maven project with `central-publishing-maven-plugin`
  pointed at Kagami and a mock Central, covering `waitUntil=uploaded`.
- Verify the scope of Central's rate limit (per egress address or per organization)
  before relying on the proxy to remove the limit, as noted in the design document.
