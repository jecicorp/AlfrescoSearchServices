# What's New for Administrators — Solr 9 Search

This guide is for **Alfresco administrators**. It explains, in plain terms, what
changes with the new search version, what you need to do when upgrading, and the new
configuration options now available. It does **not** require knowing the internals —
for that, see [solr6-to-solr9-migration.md](solr6-to-solr9-migration.md).

## In one paragraph

Search now runs on **vanilla Apache Solr 9.11.0** (instead of the old
Alfresco-patched Solr 6) on **Java 17**. The biggest operational change is that the
**indexing trackers now run as their own separate service/container**, no longer
inside Solr. Your search queries, permissions filtering and AFTS syntax behave the
same as before — but the deployment now has **two** components to run instead of one,
and a few configuration settings moved or were renamed.

## The two things you must know

### 1. A full re-index is required

You **cannot reuse the old index data**. The index format changed across major Solr
versions. On upgrade:

1. Start Solr 9 with **empty cores**.
2. Start the trackers service.
3. The trackers rebuild the whole index from the repository automatically.

Plan for a re-indexing window proportional to your repository size. Search results
will be incomplete until indexing catches up. Metadata becomes searchable first;
full-text search for a document appears a bit later (see the latency note below).

### 2. There are now two services, not one

| Before (Solr 6) | Now (Solr 9) |
|-----------------|--------------|
| Solr + trackers in one webapp | **Solr** (query + index storage) and **`pristy-indexing-trackers`** (a Spring Boot service that reads from the repository and feeds Solr) run separately |
| Tracker tuning via `solrcore.properties` | Tracker tuning via **environment variables** on the trackers service |

This separation is good news operationally: you can **restart, scale, monitor and
re-tune indexing independently** of query serving, and re-tune a running stack with
no image rebuild.

## New / changed configuration options

### Indexing behaviour — tune it live, no rebuild

All tracker settings are environment variables on the **trackers** service (prefix
`ALFRESCO_TRACKER_*`). Add them to your compose/deployment and restart that service —
**no image rebuild needed**. The full reference is in
[tracker-configuration.md](tracker-configuration.md); the ones admins reach for most:

| Environment variable | Default | What it does |
|----------------------|---------|--------------|
| `ALFRESCO_TRACKER_CRON_CONTENT` | `0/20 * * * * ?` (20 s) | **Main lever for full-text freshness.** Lower it (e.g. `0/5 * * * * ?`) to make document text searchable sooner — at the cost of more load on the transform service. |
| `ALFRESCO_TRACKER_CRON_METADATA` | `0/5 * * * * ?` (5 s) | How fast new/changed metadata becomes searchable. |
| `ALFRESCO_TRACKER_CRON_ACL` | `0/5 * * * * ?` (5 s) | How fast permission changes are reflected in search filtering. |
| `ALFRESCO_TRACKER_COMMIT_INTERVAL` | `2000` ms | Minimum time between commits. |
| `ALFRESCO_TRACKER_NEW_SEARCHER_INTERVAL` | `3000` ms | Minimum delay before new documents become visible to queries. |
| `ALFRESCO_TRACKER_BATCH_COUNT` | `5000` | Nodes fetched per tracking call — higher speeds bulk/initial indexing but uses more memory. |
| `ALFRESCO_TRACKER_CASCADE_TRACKING_ENABLED` | `true` | Whether renames/moves propagate new paths to descendants. |
| `ALFRESCO_TRACKER_SOLR_COLLECTIONS` | `alfresco,archive` | Which cores to track (must match the cores in the Solr image). |

> **Tip — faster full-text on a demo/low-volume stack:**
> ```yaml
> environment:
>   ALFRESCO_TRACKER_CRON_CONTENT: "0/5 * * * * ?"   # was 0/20
>   ALFRESCO_TRACKER_NEW_SEARCHER_INTERVAL: "1500"    # was 3000
> ```
> On a busy production repository, keep these conservative — a faster content cron
> hits the transform engine harder.

### Per-core tuning (the `archive` core is secondary)

Each setting above can be overridden **per core** with the prefix
`ALFRESCO_TRACKER_CORES_<CORE>_…`. The `archive` core (the trashcan) is rarely
searched, so it is the obvious candidate to deprioritise — track it less often
and skip full-text extraction entirely:

```yaml
environment:
  ALFRESCO_TRACKER_CORES_ARCHIVE_TRANSFORM_CONTENT: "false"      # no text extraction for trash
  ALFRESCO_TRACKER_CORES_ARCHIVE_CRON_METADATA: "0 0/5 * * * ?"  # every 5 min, not every 5 s
  ALFRESCO_TRACKER_CORES_ARCHIVE_CRON_CONTENT: "0 0/30 * * * ?"
```

The **store** each core indexes is chosen automatically: a core named `archive`
indexes the archive (trashcan) store, every other core indexes the live
workspace store. No configuration is needed for the standard layout. See
[tracker-configuration.md](tracker-configuration.md#per-core-configuration--store-selection)
for the full per-core reference.

### Permissions filtering — post-filter vs query

Permissions are not stored on the document: a node carries an `ACLID`, and the
authorities allowed to read it live in separate ACL documents. Every user-facing search
therefore joins ACL documents to node documents, and two Solr **core** properties in
`conf/solrcore.properties` control that join:

| Property | Default | Effect |
|----------|---------|--------|
| `alfresco.doPermissionChecks` | `true` | `false` disables ACL filtering entirely — every user sees every document. Never set this on a real repository; it exists for benchmarking. |
| `alfresco.postfilter` | `true` | Chooses **when** the ACL join runs (below). |

A JVM system property of the same name **overrides** the core property, so the mode can
be flipped for a whole node with `-Dalfresco.postfilter=false` without editing cores.

**`true` — post-filter (the default).** The authority filter is wrapped in a
`PostFilterQuery` (uncached, cost 200) and applied as a Solr post-filter: a collector
reads the `ACLID` of each document *already matched by the query* and tests it against
the set of readable ACLs. Cost is proportional to the number of matching documents, and
nothing per-user is retained in the `filterCache`.

**`false` — ordinary query.** The filter becomes a normal Lucene query in the `fq`. It
**scans the whole index** (every document of every segment, reading `ACLID` doc values)
to build one bitset per segment, and the resulting doc set goes into the `filterCache`.

Which to prefer:

- Keep the default for a normal ECM workload. Each user has a different set of
  authorities, so caching one index-wide bitset per user fills the `filterCache` with
  entries that are never reused.
- Consider `false` when a *single* set of authorities issues many poorly selective
  queries — a service account, a connector, a paginating export batch. The initial
  full scan is then amortised over many requests that hit the cache.

Two limits worth knowing. The post-filter only applies when the authority filter uses
its compact `AUTHSET`/`DENYSET` form, which the query parser picks whenever it can find
a separator character unused by the authority names (`:` `,` `-` `!` `+` `=` `;` `~` `/`);
if all nine appear, it falls back to individual `AUTHORITY:`/`DENIED:` clauses and the
post-filter is skipped whatever the property says. And `HybridBitSet`, which holds the
readable ACL ids, allocates a fixed 60 M-bit set per call (7.5 MB) before falling back to
a hash set for higher ids — that ceiling is not configurable.

### Solr runtime — new secure-by-default settings

Solr 9 ships "secure by default", and a few of those defaults must be turned off for
Alfresco to work. **These are already set in the provided Solr image**, but you should
know about them if you build a custom image or override the startup:

| Setting (in `solr.in.sh`) | Value | Why it's needed |
|---------------------------|-------|-----------------|
| `SOLR_JETTY_HOST` | `0.0.0.0` | Solr 9 listens only on `127.0.0.1` by default, which makes the container unreachable. |
| `SOLR_SECURITY_MANAGER_ENABLED` | `false` | Solr 9 turns on the Java SecurityManager by default, which blocks the Alfresco plugins. |
| `SOLR_MODULES` | `analysis-extras` | The ICU text-analysis components used by the Alfresco schema moved into a module that is no longer loaded by default. |
| `SOLR_MODE` | `${SOLR_MODE:-user-managed}` | Solr 10 will make **SolrCloud** the default of `bin/solr start`; standalone will then require `--user-managed`. Declaring the mode pins today's behaviour and silences the 9.x forward-notice. Written as a fallback, so an environment variable, `ZK_HOST`, or `bin/solr start -c` still wins. |

`solr.allowPaths` (file-access allow-list) is also configured for you in the image.

This distribution runs Solr **standalone** (Solr's own term: *user-managed*), not
SolrCloud, and that is a property of the codebase rather than of the image: cores are
created on disk with a `core.properties` and a local `conf/solrcore.properties` carrying
each core's Alfresco settings (`alfresco.stores`, `alfresco.host`, `alfresco.secureComms`),
the trackers open a plain `HttpSolrClient` on one base URL, and backups drive the per-core
`ReplicationHandler`. SolrCloud would need a configset in ZooKeeper, collections created
through the Collections API, per-collection rather than per-core properties, a
`CloudSolrClient` and the Collections API for backups.

**Sharding is not available in this release, by either model.** The Alfresco model — one
standalone core per shard, each announcing itself to the repository, each tracker keeping
only the nodes the repository routes to it — lost its index-time routing when the trackers
were split out: `MetadataTracker.filterNodes` returns every node unchanged, no tracker sends
a `ShardState`, and no `DocRouter` survived. The `shard.method` key still present in
`solrcore.properties` is inert. What remains is the surrounding plumbing (the `ShardState`
argument of the repository client, the `NON_SHARD_*` node statuses, the repository-side
registry timeout in the `solr9` subsystem) and the distributed **query** path, which the
`AlfrescoDistributed*IT` classes still exercise by partitioning documents themselves. So a
deployment runs one core per store; scaling is vertical, or by read-only replicas fed
through the `ReplicationHandler`.

Kubernetes does **not** require SolrCloud: a standalone deployment maps onto a StatefulSet
with one core per pod and its own volume, which is how the Alfresco charts do it. Should
SolrCloud support ever land, `SOLR_MODE` is the switch — hence the fallback form above.

### Node configuration (`solr.xml`) is refreshed at every start

`solrhome/solr.xml` carries the **node-level** settings: `allowPaths` (file access),
`allowUrls` (the `shards` allow-list) and `maxBooleanClauses` (the global clause limit).
Every value in it comes from a system property the image already sets, so **there is
nothing to hand-edit there**.

That file lives inside `solrhome`, which is a mounted volume — and Docker seeds an image's
content into a volume **only when it is a named volume and empty**, never into a bind
mount. A `solrhome` initialised by an older image therefore kept its original `solr.xml`
across every image upgrade, silently. To close that, the image keeps a pristine copy
outside the mount (`/opt/pristy-search-services/solr-defaults/solr.xml`) and the entrypoint
copies it over `solrhome/solr.xml` at **every** start; the first refresh preserves what was
there as `solr.xml.bak`.

Two symptoms of an out-of-date `solr.xml`, both silent apart from one log line:

```
WARN  SolrConfig  solrconfig.xml: <maxBooleanClauses> of 10000 is greater than
                  global limit of 1024 and will have no effect
```
The global limit stays at Lucene's 1024 default, so a wide wildcard expansion or a large
CMIS `IN` list fails with `TooManyClauses`.

```
solr.xml property 'allowUrls' not configured but required
```
Every distributed (sharded) query fails.

Neither can be worked around with a `-D` flag: since Solr 8.6 those properties are only
substituted **into `solr.xml`**, so with no matching placeholder in the file the flag is
inert. Before this refresh existed, the only fixes were to edit the file in place or
recreate the mount.

### Cross-locale search (`shared.properties`)

The trackers index every `d:text`, `d:mltext` and `d:content` value twice: once analysed in
the language of the node (`sys:locale`) and once in a language-independent field. Content
is analysed in the language detected in its text when the detection is clear
(`alfresco.tracker.detect-content-language`, see `tracker-configuration.md`). Queries
read the second field only for the data types listed as `alfresco.cross.locale.datatype.*`
in `solrhome/conf/shared.properties`. The file ships with `text`, `content` and `mltext`
enabled.

Without those lines a search depends on the language the client sends
(`Accept-Language`): a French browser finds no `d:text` value at all, and no content or
`d:mltext` value of a node created in another language.

`shared.properties` is not refreshed like `solr.xml`. On an existing install, uncomment the
three lines in the mounted file, restart Solr, then run a
[full re-index](#full-re-index-in-place-vs-bluegreen-near-zero-downtime): documents indexed
before carry no language-independent field.

### Repository side: the `solr9` search subsystem

Because Solr is now vanilla and the admin control plane lives in the trackers, the
**Alfresco Repository** must use a matching search subsystem. This project ships a
`solr9` Search subsystem as the `pristy-search-subsystem-solr9` module — a
resources-only JAR that just needs to be on the Repository classpath (`WEB-INF/lib`).
It behaves like the stock `solr6` subsystem except that Alfresco's **admin** HTTP
client (the `SUMMARY`/`REPORT`/`STATUS`/… actions) is pointed at the trackers service,
while search queries and the internal health ping stay on Solr.

Enable and configure it in `alfresco-global.properties` (or `-D`):

| Property | Value | Notes |
|----------|-------|-------|
| `index.subsystem.name` | `solr9` | Selects the subsystem. |
| `solr.host` / `solr.port` | Solr host / `8983` | Query + ping channel (unchanged). |
| `solr.tracker.host` | trackers host | **Required.** Defaults to `localhost`; if unset, admin calls fail with `Connection refused`. Must be reachable from the ACS container. |
| `solr.tracker.port` | `8085` | Trackers admin port (`none`/`secret` mode). |
| `solr.tracker.port.ssl` | `8085` | Trackers admin TLS port (`https`/mTLS mode). |

In `https`/mTLS mode the trackers admin server must have TLS enabled
(`TRACKER_SERVER_SSL_ENABLED=true`); `solr.tracker.secureComms` / `solr.tracker.sharedSecret`
default to the Solr channel's values, so a single-secret stack needs no extra config.

The **OOTBee Support Tools → "Solr Tracking"** admin page works against `solr9`
provided the addon recognises the `solr9` subsystem name (older builds only know
`solr`/`solr4`/`solr6`); the trackers serve `SUMMARY` (with stock-compatible field
names) and proxy `STATUS` to Solr.

> The `solr9` support for the addon is **not yet merged upstream**: build and deploy
> `ootbee-support-tools` from the **`feature/solr9`** branch (pull request pending on
> the upstream project). A stock/released OOTBee addon does not recognise `solr9`.

### Things that moved or were renamed

If you previously customised Solr config files, note these:

- **Logging is now Log4j 2.** If you tuned log levels, the format changed from the old
  Log4j 1.x `log4j.properties` style. Adjust your log configuration accordingly.
- **Cache settings renamed in `solrconfig.xml`.** The old `solr.LRUCache` /
  `solr.FastLRUCache` no longer exist — all caches now use `solr.CaffeineCache`. If
  you had custom cache sizes, re-apply them with the new class name.
- **Highlighting** is pinned to the original (field-mapping) highlighter via
  `hl.method=original`, so snippet highlighting keeps working with Alfresco field
  names. No action needed; just don't override it.

## What stays the same

You do **not** need to relearn day-to-day search administration:

- The **AFTS / search query language** and the public search API are unchanged.
- **Permission (ACL) filtering** behaves the same — denied documents stay hidden.
- The default cores are still **`alfresco`** and **`archive`**.
- Highlighting, faceting and ancestor-path (APATH) drill-down work as before.

## After upgrading — quick verification

1. Both services are up: Solr responds, and the trackers service logs indexing cycles.
2. Cores exist (`alfresco`, `archive`) and document counts are climbing toward the
   repository node count.
3. A newly uploaded document becomes findable **by name** within a few seconds and
   **by its content** within ~25–30 s (default cadence).
4. Sorting on title/name, faceting, and highlighting all return results.

## Troubleshooting quick reference

| Symptom | Likely cause / action |
|---------|-----------------------|
| Solr unreachable from other containers | `SOLR_JETTY_HOST` not set to `0.0.0.0` in a custom image. |
| Plugins fail with security/access errors | `SOLR_SECURITY_MANAGER_ENABLED` not set to `false`. |
| Schema fails to load mentioning ICU / analysis | `SOLR_MODULES=analysis-extras` missing. |
| Documents searchable by name but not by content | Normal during the content-indexing lag; if persistent, lower/inspect `ALFRESCO_TRACKER_CRON_CONTENT` and check the transform service. |
| Index count stuck at 0 | Trackers service not running or not pointed at the right cores (`ALFRESCO_TRACKER_SOLR_COLLECTIONS`). |
| `alfresco` and `archive` cores show identical document counts | The `archive` core is indexing the live store instead of the trashcan. Check the trackers startup log for `[core 'archive'] store=archive://SpacesStore`; if it shows `workspace://…`, the store was misconfigured. Fixed in current versions (store resolved per core). After fixing, rebuild the archive index in place (see the *Full re-index* section below). |
| ACL deny filtering questions | See [debugging.md](debugging.md) (`processedDenies`). |
| Container `Up`, nothing works, requests answer `404` | Solr's `CoreContainer` failed to start while Jetty kept serving — the container healthcheck reports `unhealthy`, `docker ps` alone does not. Read the first 50 log lines: `SOLR_MODE=solrcloud` without `ZK_HOST` fails this way (*Cannot start Solr in cloud mode - no cloud config provided*), as does an unloadable schema. |
| Admin page / admin action fails with `ConnectException: Connection refused` | `solr.tracker.host` not set (defaults to `localhost`) or the trackers admin port unreachable from ACS. In `https` mode also check `solr.tracker.port.ssl` and that the trackers admin server has TLS enabled. See *Repository side: the `solr9` search subsystem*. |
| Admin page / admin action fails with `401` | The trackers run with `alfresco.tracker.server.secure-comms: secret` and the repository's `solr.tracker.sharedSecret` does not match `alfresco.tracker.server.shared-secret`. |
| Admin page / admin action fails with `401`, not `Connection refused` | The repository has `solr.tracker.secureComms=none` while the trackers run in `secret` mode: the repository sends no header. Set the repository to `secret` with the same secret. |
| OOTBee "Solr Tracking" page shows *Web Script Status 500* / `coreNames`/`… Active` null | Repository not on the `solr9` subsystem, or an `ootbee-support-tools` build that predates `solr9` support. Set `index.subsystem.name=solr9` and deploy an addon build with `solr9` support. |

## Container health

The image declares a `HEALTHCHECK` (`solr-healthcheck.sh`) calling
`GET /solr/admin/info/health`, because `Up` says nothing about Solr: Jetty keeps serving
when the `CoreContainer` fails to start. A 403 counts as healthy — no `secureComms` mode
exempts a path, and the probe carries no secret.

- **`https` mode may report `unhealthy` legitimately.** The probe presents the node's own
  keystore as its client certificate; if that certificate is server-only, it cannot pass
  `clientAuth=need`. Override the check in the orchestrator rather than loosening it.
- `SOLR_HEALTHCHECK_REQUIRE_HEALTHY_CORES=true` additionally fails the probe while a core
  is not ACTIVE. Cloud mode only, and off by default: a recovering replica would otherwise
  invite a restart mid-recovery.

## Operations: reports & on-demand reindex

Indexing reports and maintenance actions are served by the **trackers** service on
`:8085` (Solr stays vanilla — the old `/solr/admin/cores?action=…` handler now
lives here). Every request carries the shared secret; the examples assume `SECRET`
holds the value of `alfresco.tracker.server.shared-secret`. The most useful:

```bash
# Is indexing caught up? (per-core stats + TXLag/AclTXLag)
curl -H "X-Alfresco-Search-Secret: $SECRET" -s "http://<trackers>:8085/api/admin/summary" | python3 -m json.tool

# Index consistency report (missing/duplicated/error docs)
curl -H "X-Alfresco-Search-Secret: $SECRET" -s "http://<trackers>:8085/api/admin/report?core=alfresco" | python3 -m json.tool

# Status of one node (by DBID)
curl -H "X-Alfresco-Search-Secret: $SECRET" -s "http://<trackers>:8085/api/admin/node-report?nodeid=<DBID>&core=alfresco"

# Reindex a node / transaction / AFTS query on demand
curl -H "X-Alfresco-Search-Secret: $SECRET" -s -X POST "http://<trackers>:8085/api/admin/reindex?nodeid=<DBID>&core=alfresco"
curl -H "X-Alfresco-Search-Secret: $SECRET" -s -X POST "http://<trackers>:8085/api/admin/reindex?txid=<TXID>&core=alfresco"

# Inspect and retry error nodes
curl -H "X-Alfresco-Search-Secret: $SECRET" -s "http://<trackers>:8085/actuator/repairreport"
curl -H "X-Alfresco-Search-Secret: $SECRET" -s -X POST "http://<trackers>:8085/api/admin/retry?core=alfresco"
```

Full action list, parameters and the Solr-compat alias:
[tracker-admin-endpoints.md](tracker-admin-endpoints.md).

## Backup & restore

Index backup is now driven by the **trackers** service, not the repository. Under
Solr 9 the old repository-driven backup (`SolrBackupJob` → Solr ReplicationHandler)
fails with **HTTP 400** because the backup `location` is outside Solr's
`solr.allowPaths`. The trackers drive the same ReplicationHandler, but the backup
directory is added to `allowPaths` in the Solr image (`SOLR_BACKUP_DIR`,
default `/backup/solr`).

Why bother, since the index can always be rebuilt from the repository? Because on
a large index a full re-index can take **days**. A backup lets you restore the
last snapshot and re-index only the **delta** since it was taken.

```bash
# On-demand backup of all cores (into the configured location)
curl -H "X-Alfresco-Search-Secret: $SECRET" -s -X POST "http://<trackers>:8085/api/admin/backup"

# Restore a core from the latest snapshot, then let the tracker catch up the delta
curl -H "X-Alfresco-Search-Secret: $SECRET" -s -X POST "http://<trackers>:8085/api/admin/restore?core=alfresco"
```

Scheduled backups are opt-in — enable and tune them per core with
`alfresco.tracker.backup.*` (default: monthly, keep 2). See
[tracker-configuration.md](tracker-configuration.md#backup--alfrescotrackerbackup).

**Two operational requirements:**

1. **Dedicated backup volume.** `location` must be inside `solr.allowPaths` (done
   in the image) **and** should point at a volume on a *separate physical disk*
   from the index data dir — otherwise a saturated or lost data disk takes the
   backup down with it. Mount that volume at `SOLR_BACKUP_DIR` on the Solr
   container. Each snapshot is a full copy of the index, so size the volume as
   `index size × number-to-keep`.

   Snapshots are written under `<location>/<core>` and Solr **refuses to create
   that directory itself** (since SOLR-7374 / Solr 6.2). The image entrypoint
   creates `$SOLR_BACKUP_DIR/<core>` for the default cores (`alfresco archive`)
   at every start; when tracking custom cores, list them in the
   `SOLR_BACKUP_CORES` environment variable of the Solr container (space
   separated), or create the directories on the backup volume yourself.
2. **Disable the legacy repository-driven backup.** On the Alfresco side, stop the
   repository from driving the (now-400ing) Solr backup — see below.

> **Warning — do these as a pair.** The trackers-side backup is **opt-in**
> (`alfresco.tracker.backup.enabled` defaults to `false`). If you neutralise the
> legacy repository jobs without setting `ALFRESCO_TRACKER_BACKUP_ENABLED=true`
> on the trackers, **no index backup runs at all**: the old job at least failed
> loudly with HTTP 400 on every run, the new situation is silent. The trackers
> log a `WARN` at startup when zero backup jobs are registered — treat it as an
> action item.

### Restore → resume (partial re-index)

After `restore`, Solr swaps in the restored index and the tracker derives its
resume point from the highest transaction present in that index, so it re-indexes
only what changed since the backup — not the whole repository. The larger the
backup interval, the larger that delta, so pick the schedule accordingly
(monthly keeps copy I/O low; weekly shortens recovery).

### Disable the legacy repository-driven backup

This is an **Alfresco-side** change (not in this repository). In
`alfresco-global.properties`, neutralise the repository's Solr backup jobs so they
stop firing (and stop 400ing) — the trackers own backups now:

```properties
# Backups are driven by the trackers service; disable the repo-driven jobs.
solr.backup.alfresco.cronExpression=* * * * * ? 2099
solr.backup.archive.cronExpression=* * * * * ? 2099
solr.backup.alfresco.numberToKeep=0
solr.backup.archive.numberToKeep=0
```

(A cron pinned to year 2099 effectively never fires. Confirm the exact property
names against your deployed ACS version.)

## Full re-index: in-place vs blue/green (near-zero downtime)

The on-demand actions above target a **single** node/transaction/query. Sometimes you
need to rebuild a **whole core** from scratch: after a content-model change that alters
how documents are indexed, after fixing a misconfiguration (e.g. the per-core store mix-up
above), to recover from index corruption, or on a major upgrade. There are two ways to do
it, with a clear trade-off between simplicity and search availability.

### Option A — in-place (simple, search degraded during the rebuild)

This is the same flow as the mandatory upgrade re-index: empty the core, let the trackers
rebuild it.

1. Stop the trackers service (so it does not re-commit while you empty the core).
2. Empty the core with a Solr delete-by-query and commit — a standard Solr command, no
   helper script:
   ```bash
   SECRET="<your X-Alfresco-Search-Secret>"
   curl -s -X POST "http://<solr>:8983/solr/alfresco/update?commit=true" \
     -H "Content-Type: application/json" \
     -H "X-Alfresco-Search-Secret: $SECRET" \
     -d '{"delete":{"query":"*:*"}}'
   ```
3. Start the trackers. The index is now empty, so the resume point is "nothing indexed" and
   the trackers rebuild from transaction 1. (Restarting is what forces them to re-read the
   resume point from the index — this relies on the resume point being derived from the
   index; see [debugging.md](debugging.md#the-trackers-re-index-everything-on-every-restart).)
4. Watch `GET /api/admin/summary` until `TXLag`/`AclTXLag` reach ~0.

While step 3 runs, **search results on that core are incomplete** — metadata reappears
first, full-text a bit later. There is no going back once step 2 is done.

### Option B — blue/green with a parallel core and SWAP (near-zero downtime)

Build a fresh index *next to* the live one, then swap them atomically. The live core keeps
serving complete results the entire time; users see the new index only at the instant of
the swap.

1. **Create the rebuild core**, named after its creation date (`alfresco-<YYYY-MM-DD>`): its
   directory keeps that name after the swap, and so tells when the live index was built. Its
   store is auto-selected by name — any name other than `archive` maps to the live workspace
   store, so no override is needed:
   ```bash
   SECRET="<your X-Alfresco-Search-Secret>"
   curl -s -X POST "http://<trackers>:8085/api/admin/new-core" \
     -H "X-Alfresco-Search-Secret: $SECRET" \
     -d "coreName=alfresco-2026-11-30" -d "template=rerank"
   ```
   The core reads the template's `conf/solrcore.properties`. One created by an older trackers service has none:
   copy another core's `conf/solrcore.properties` into its `conf/`, minus the `data.dir.*` and `alfresco.stores`
   lines, then restart Solr.
2. **Have the trackers index it in parallel.** Add the core to the tracked list and restart
   the trackers service:
   ```yaml
   environment:
     ALFRESCO_TRACKER_SOLR_COLLECTIONS: "alfresco,archive,alfresco-2026-11-30"
   ```
   The rebuild core starts from transaction 1 while `alfresco` stays current. Verify the
   store binding in the trackers startup log: `[core 'alfresco-2026-11-30'] store=workspace://SpacesStore`.
   To limit the extra load on the repository and transform engine, give the rebuild core
   slower crons via `ALFRESCO_TRACKER_CORES_ALFRESCO20261130_*` overrides during catch-up.
3. **Wait until it has caught up.** Compare it to the live core and confirm consistency:
   ```bash
   curl -H "X-Alfresco-Search-Secret: $SECRET" -s "http://<trackers>:8085/api/admin/summary" | python3 -m json.tool
   curl -H "X-Alfresco-Search-Secret: $SECRET" -s "http://<trackers>:8085/api/admin/report?core=alfresco-2026-11-30" | python3 -m json.tool
   ```
   Proceed only when `TXLag`/`AclTXLag` ≈ 0 **and** the report shows no missing/error docs.
   (Heed the silent-skip behaviour: trust `summary`/`report`, not the HTTP status code.)
4. **Swap atomically.** This is a *Solr* core action (`:8983`), not a trackers action — the
   trackers module does not wrap it, but vanilla Solr 9 standalone provides it:
   ```bash
   # briefly stop the trackers so no transaction lands mid-swap, then:
   curl -s "http://<solr>:8983/solr/admin/cores?action=SWAP&core=alfresco-2026-11-30&other=alfresco" \
     -H "X-Alfresco-Search-Secret: $SECRET"
   ```
   The name `alfresco` now serves the freshly built index. **Restart the trackers**: on
   restart they re-derive the resume point from the new `alfresco` index and continue from
   there — which only works if the trackers read their resume point from the index; see
   [debugging.md](debugging.md#the-trackers-re-index-everything-on-every-restart).

   SWAP exchanges the names, not the directories: `alfresco` now lives in
   `solrhome/alfresco-2026-11-30`, the old index in `solrhome/alfresco`. Find a core's
   directory from the `name=` of its `core.properties`, never from its name.
5. **Clean up.** Remove the rebuild core from `ALFRESCO_TRACKER_SOLR_COLLECTIONS`, then drop
   the now-stale old index (it is currently named `alfresco-2026-11-30` after the swap).
   `deleteFiles=true` deletes its index and its directory (`solrhome/alfresco`); without it
   the core is only unloaded and its files stay on disk:
   ```bash
   curl -s -X POST "http://<trackers>:8085/api/admin/remove-core" \
     -H "X-Alfresco-Search-Secret: $SECRET" -d "coreName=alfresco-2026-11-30" -d "deleteFiles=true"
   ```

If the new index turns out to be wrong, you have **not lost anything**: SWAP again to put
the old index back under the `alfresco` name before you remove anything.

### Which to choose

| | Option A — in-place | Option B — blue/green (SWAP) |
|---|---------------------|------------------------------|
| **Search during rebuild** | Incomplete for the whole window | Complete on the old index until the swap instant |
| **Complexity** | Low — purge + restart | Higher — parallel core, monitor, swap, cleanup |
| **Disk** | One index | ~2× the core's size while both exist |
| **Repository load** | One tracking flow | ~2× polling during catch-up (throttle the rebuild core) |
| **Rollback** | None — once purged, the old index is gone | Old index kept until you remove it; swap back to undo |
| **Best for** | Maintenance windows, small repos, the mandatory upgrade re-index | Large/production repos where search must stay available |

Rule of thumb: use **in-place** when you already have a maintenance window or the repository
is small; use **blue/green** when search must remain fully available and you have the disk
headroom for a second copy of the core.

## See also

- [tracker-admin-endpoints.md](tracker-admin-endpoints.md) — reports & reindex REST API reference.
- [tracker-configuration.md](tracker-configuration.md) — full tracker tuning reference.
- [solr6-to-solr9-migration.md](solr6-to-solr9-migration.md) — technical migration details.
