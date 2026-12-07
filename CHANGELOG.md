# Changelog

All notable changes to Pristy Search Services are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

Version numbers are plain, without a `v` prefix, matching the Git tags.


## [1.5.2] - 2026-12-07

### Bug Fixes

- *(docker)* Base the Solr image on AlmaLinux 9, with OpenJDK 21.0.13.1
  (Java4Shell, CVE-2026-114938)
- *(docker)* Drop the emSign root blocking: the AlmaLinux 9 trust store no
  longer holds emSign ECC Root CA - G3
- *(docker)* Run the trackers image on AlmaLinux 9, with OpenJDK 21.0.13.1
- *(docker)* Raise the Solr open files limit in the dev and e2e stacks
- *(docker)* Create the per-core backup directories at start
  (`SOLR_BACKUP_CORES`, default `alfresco archive`)

### Refactor

- *(docker)* Slim the Solr image build (651 MB instead of 939 MB). The default
  command is now `solr-init-core.sh`, and `search_config_setup.sh` is removed


## [1.5.1] - 2026-12-06

### Features

- *(admin)* Delete core files on remove-core

### Bug Fixes

- *(query)* Answer 400 on unknown prefix
- *(search)* Log refused AFTS queries in one line
- *(repair)* Leave commits to the CommitTracker
- *(trackers)* Honour transform-content per core
- *(deps)* Bump kafka, jackson, guava and lz4
- *(commit)* Stop overlapping searchers on a core
- *(search)* Skip core properties not found
- *(admin)* Give new cores their template properties
- *(trackers)* Bind dashed core overrides
- *(commit)* Stop committing an idle core
- *(audit)* Read the consumer lag via Admin

### Testing

- *(trackers)* Cover transform-content wiring
- *(admin)* Cover remove-core and new-core params


## [1.5.0] - 2026-11-25

### Breaking Changes

- *(trackers)* The trackers API now requires the shared secret by default
  (`ALFRESCO_TRACKER_SERVER_SECURECOMMS=secret`), and a blank
  `ALFRESCO_TRACKER_SERVER_SHAREDSECRET` refuses startup. Set it to the repository's
  `solr.tracker.sharedSecret` (default `solr.sharedSecret`) before upgrading, or set
  `ALFRESCO_TRACKER_SERVER_SECURECOMMS=none` to keep the 1.4 behaviour.

### Features

- *(audit)* Add vanilla audit solr core
- *(audit)* Map kafka events to solr documents
- *(audit)* Consume audit topic into solr
- *(audit)* Build the permission filter
- *(audit)* Serve audit queries over api v1
- *(audit)* Purge the index on retention
- *(audit)* Report consumer lag as health
- *(audit)* Let an operator forbid unfiltered reads
- *(audit)* Page the audit api by offset
- *(trackers)* Guard the API with a shared secret
- *(trackers)* Exempt the progress surface
- *(audit)* Filter a facet on a value prefix
- *(audit)* Add a contains filter to the facets

### Documentation

- *(audit)* Declare the lag threshold setting
- *(audit)* Document the authority divergence
- *(api)* Explain capability since vs snapshot
- *(audit)* Document paging modes, drop dup test
- *(audit)* Document offset paging on events
- *(trackers)* Document the inbound secret
- *(trackers)* Note invalid secure-comms refuses
- *(mtls)* Set the inbound mode for mTLS
- *(admin)* Add the secret to the recipes
- *(trackers)* Pin the expected header name
- *(progress)* State the exemption and its cost
- *(trackers)* Name every unauthenticated path
- *(audit)* Javadoc the audit api contract
- *(audit)* Javadoc the audit indexing classes
- Index release docs and add trademark notice

### Refactor

- *(trackers)* Drop unused AuditConfig
- *(audit)* Drop the allow-unfiltered flag

### Styling

- *(audit)* End AuditIndexer with a newline

### Testing

- *(audit)* Exempt audit from schema check
- *(audit)* Pin the audit.search capability gate
- *(audit)* Pin the permission filter equivalence
- *(audit)* Mirror the production filter shape
- *(audit)* Pin privileged authority widening
- *(audit)* Harden the equivalence test guards
- *(audit)* Exercise the cross-core join end to end
- *(e2e)* Send the trackers shared secret
- *(audit)* Pin the unfiltered authority refusal
- *(e2e)* Cover and wire the mTLS admin client
- *(e2e)* Create the audit core in the e2e stack
- *(audit)* Make the equivalence test portable
- *(e2e)* Align search tests with cross-locale
- *(progress)* Cover the progress CORS mapping


## [1.4.0] - 2026-11-10

### Features

- *(trackers)* Report content extraction per core
- *(trackers)* Detect the language of content

### Bug Fixes

- *(trackers)* Lower repair-max-retries default to 3
- *(trackers)* Index text properties cross-locale
- *(trackers)* Keep nodes on acl reindex


## [1.3.0] - 2026-11-01

### Features

- *(deps)* Upgrade Solr to 9.11.0
- *(trackers)* Retry failed content transforms

### Bug Fixes

- *(deps)* Accept two Spring 6.2 CVEs until Boot 4
- *(docker)* Distrust the eMudhra emSign roots
- *(trackers)* Retry content on repository failure


## [1.2.0] - 2026-10-04

### Features

- *(diagnostic)* Add a progress listener
- *(trackers)* Report index-comparison progress
- *(trackers)* Report metadata db-walk progress
- *(trackers)* Report ACL db-walk progress
- *(diagnostic)* Map the diagnostic document
- *(diagnostic)* Store the last result in Solr
- *(diagnostic)* Add the job snapshot
- *(diagnostic)* Run the diagnostic as a job
- *(diagnostic)* Cancel a running diagnostic
- *(diagnostic)* Restore the last result
- *(diagnostic)* Stream throttled job events
- *(api)* Serve the index diagnostic job
- *(api)* Advertise index.diagnostic
- *(tracker)* Fire a tracker job once on demand
- *(tracker)* Notify listeners after a commit
- *(await)* Validate index await requests
- *(await)* Stream index await events
- *(await)* Probe the index for awaited nodes
- *(await)* Read the repository state of nodes
- *(await)* Track waiters and their capacity
- *(await)* Wait for nodes to become searchable
- *(await)* Drive the trackers through Quartz
- *(api)* Serve POST /api/v1/index/await
- *(api)* Advertise and document index.await
- *(trackers)* Set the scheduler thread count

### Bug Fixes

- *(diagnostic)* Fail the job on an Error
- *(diagnostic)* Restore off the request path
- *(diagnostic)* Read the snapshot under lock
- *(diagnostic)* Send stream events off job thread
- *(diagnostic)* Fall back to collections early
- *(diagnostic)* Harden restore of stored result
- *(tracker)* Isolate failing commit listeners
- *(await)* Drop pending delays at shutdown
- *(await)* Advertise index.await from its bean
- *(await)* Read the repository on its own thread
- *(await)* Coalesce the checks after a commit
- *(await)* Rerun for requests past the cutoff
- *(api)* Set capability since to 1.2
- *(search)* Propagate content size read errors
- *(search)* Keep the keystore load error cause
- *(deps)* Bump ZooKeeper to 3.9.6
- *(deps)* Drop the unused CXF stack

### Documentation

- *(diagnostic)* Describe the stream sender
- *(readme)* Rework the README around a quick start and highlights
- *(await)* State the await IOException contract
- *(await)* Describe the extra run and NTP need

### Refactor

- *(admin)* Extract the per-core report

### Styling

- *(diagnostic)* Keep license header spacing

### Testing

- *(diagnostic)* Guard index counts
- *(diagnostic)* Pin rerun, Error and no-commit
- *(e2e)* Wait for every exact term document


## [1.1.1] - 2026-09-30

### Features

- *(docker)* Publish both images for linux/amd64 and linux/arm64

### Bug Fixes

- *(docker)* Probe the trackers health over mTLS when the admin server uses TLS

### Changed

- *(docker)* Run both images on Java 21; the bytecode still targets Java 17
- *(docker)* Use curl for every health probe and drop wget from the Solr image


## [1.1.0] - 2026-09-23

### Features

- *(trackers)* Add node index status API v1
- *(bench)* Add the large-folder indexing benchmark
- *(trackers)* Time transaction document writing in SUMMARY
- *(trackers)* Make batch sizes and parallelism configurable per core
- *(trackers)* Let the RepairTracker pick up error node documents
- *(api)* Advertise the service version and its capabilities at /api/v1
- *(bench)* Exercise the ACL and cascade trackers, and align their pools on 8
- *(docker)* Add a healthcheck to the Solr image
- *(trackers)* Stream live indexing progress and serve a standalone page
- *(solr)* Add a rerankRecent core template that favours recent documents
- *(solr)* Record the source template in core.properties

### Bug Fixes

- *(dev)* Add the missing front-end env-config files
- *(deps)* Bump netty to 4.1.138.Final (CVE-2026-75595)
- *(trackers)* Keep the transaction cursor advancing past indexed batches
- *(trackers)* Restore the per-node indexing timings reported by SUMMARY
- *(dev)* Give the trackers a real heap, and let the benchmark re-index alone
- *(license)* Stamp the Pristy header on the index status API
- *(bench)* Match the longest memory unit, not the first one
- *(trackers)* Write the unindexed and error node documents again
- *(api)* Stop interpolating the raw node reference into the Lucene query
- *(api)* Answer 404 when the node reference resolves to nothing
- *(trackers)* Stop swallowing an unavailable Solr on the write path
- *(trackers)* Keep one source of tuning defaults, and apply the measured one
- *(docker)* Give the trackers image a real heap, not just the dev stack
- *(solr)* Answer JSON queries with application/json, not text/plain
- *(progress)* Resolve the API relative to the page, not to the origin
- *(packaging)* Ship the stock Solr 9.10 admin console

### Documentation

- *(bench)* Record what the large-folder benchmark actually found
- *(bench)* Warn that run rank dominates most measured differences
- *(bench)* Record that parallelism and batch size do not move throughput

### Performance

- *(trackers)* Fetch node metadata per batch instead of per node
- *(trackers)* Write a batch of node documents in one Solr update

### Testing

- *(e2e)* Split the score assertion out of searchOnIndexedData


## [1.0.0] - 2026-09-04

First release under the **Pristy Search Services** name. The project is a community
fork of Alfresco Search Services, rebuilt around vanilla Solr 9 with the indexing
trackers split out into their own service. A full re-index is required when coming
from any Alfresco Search Services release: Lucene 9 cannot read a Lucene 6 index.

### Changed — project identity

- Renamed to **pristy-search-services**, hosted at
  <https://gitlab.com/pristy-oss/pristy-search-services>.
- Maven coordinates moved to the `fr.pristy` group; every module artifact is now
  `pristy-*` (`pristy-search`, `pristy-solrclient-lib`, `pristy-indexing-trackers`,
  `pristy-search-subsystem-solr9`, `pristy-search-services`).
- Container install path is now `/opt/pristy-search-services`.
- Docker images published to Docker Hub as `jeci/pristy-search-services` and
  `jeci/pristy-indexing-trackers`.
- JARs published to the project's GitLab Package Registry, readable without
  authentication. Maven Central publication (namespace `fr.pristy`) is planned for 1.1.
- Java packages stay under `org.alfresco.*`: they are referenced by name from
  `schema.xml` and `solrconfig.xml`, and renaming them would break existing cores
  for no benefit.

### Changed — search tier

- **Solr 6.6.5 (Alfresco-patched) → Solr 9.10.1 / Lucene 9.12.3 (vanilla)**, via an
  intermediate Solr 8.11.4 step. No Alfresco-patched Solr build is used any more.
  See `docs/solr6-to-solr9-migration.md`.
- Java 11 → 17, Log4j 1.x → Log4j 2, ZooKeeper 3.4.14 → 3.6.3.
- Dropped the `alfresco-xmlfactory` dependency; Solr 8+ has built-in XXE protection
  and the library was blocking XInclude in `schema.xml`.

### Added

- **Standalone indexing trackers** (`pristy-indexing-trackers`): a Spring Boot 3.4
  service that polls the repository and indexes through SolrJ, instead of running
  inside the Solr webapp. Solr itself is now vanilla.
- **Admin endpoints on the trackers service** (`:8085`): `SUMMARY`, `REPORT`,
  `NODECHECK`, `PURGE`, `REINDEX` and friends, with a Solr-compatible alias so
  classic Alfresco tooling keeps working. `STATUS` is proxied to Solr's native
  CoreAdmin. See `docs/tracker-admin-endpoints.md`.
- **`solr9` Search subsystem** for the Alfresco repository
  (`pristy-search-subsystem-solr9`): routes admin actions to the trackers service
  while queries stay on Solr. Enable with `-Dindex.subsystem.name=solr9`.
- **RepairTracker**: nodes that fail to index are marked `HAS_INDEXING_ERROR` and
  retried by pluggable strategies, with a report at `/actuator/repairreport`.
- **Tracker-driven backup and restore**: per-core scheduled backups through the Solr
  ReplicationHandler, exposed as `BACKUP`/`RESTORE` admin actions. Replaces the
  repository-driven `SolrBackupJob`, which fails under Solr 9 (`solr.allowPaths`).
- **`https` secureComms mode**: mutual TLS, Jetty-native, PKCS12 keystores, each
  channel configurable independently. See `docs/secure-comms-https.md`.
- Per-core tracker configuration, with the tracked store resolved by convention and
  logged at startup. See `docs/tracker-configuration.md`.
- CI: unit tests, CycloneDX SBOMs and a Trivy dependency scan on every pipeline.

### Removed

- Enterprise-only components: Insight Engine, Zeppelin and governance services,
  along with the Alfresco enterprise Maven repositories.
- `Solr4X509ServletFilter` and the Solr 6 `HttpClientUtil` shared-secret
  interceptor, both obsolete now that TLS is handled by Jetty.
- `XSLTResponseWriter` from `solrconfig.xml` (removed from `solr-core` in Solr 9).

### Fixed

- Cross-locale content search: text is indexed without a locale prefix, and
  properties are written to both localised and non-localised fields.
- Sorting on `text`/`mltext` fields: read `SORTED` docvalues in the collatable
  comparators (Lucene 9 changed the docvalues type).
- Highlighting: forced `hl.method=original` so the Alfresco field-mapping
  highlighter is used.
- Cascade re-indexing of descendants on rename or move.
- Each core's tracked store is now resolved per core; previously a core with no
  explicit `alfresco.stores` silently indexed the live workspace, leaving the
  `alfresco` and `archive` cores with identical indexes.
- Node configuration (`solrhome/solr.xml`) is refreshed from the image at every
  container start. It sits inside the mounted `solrhome`, so a mount created by an
  earlier image kept its original copy through every upgrade — leaving the global
  `maxBooleanClauses` at Lucene's 1024 default and no `allowUrls` for distributed
  queries. Neither is fixable with a `-D` flag, since those properties are only
  substituted into that file. The previous copy is preserved as `solr.xml.bak`.
- Removed the declarations Solr 9 ignores from the shipped `solrconfig.xml`
  (`<jmx />`, `enableRemoteStreaming`) and pinned `luceneMatchVersion` to `9.12.3`
  instead of `LATEST`, so index-time analysis no longer follows whatever Lucene a
  future Solr release embeds.
- The image now declares `SOLR_MODE="${SOLR_MODE:-user-managed}"`. Solr 10 will start
  `bin/solr` in SolrCloud mode by default; this distribution is standalone (cores
  discovered from `core.properties`, no ZooKeeper), so the mode is stated explicitly
  rather than inherited from a default that is about to change. It stays a fallback,
  so an environment variable, `ZK_HOST` or `-c` still selects SolrCloud.

### Known limitations

- **Sharding is not supported**, by either model. A deployment runs one core per store;
  scaling is vertical, or horizontal through read-only replicas fed by the
  `ReplicationHandler`. Alfresco's dynamic sharding (one standalone core per shard, each
  announcing itself to the repository, each tracker keeping only the nodes routed to it)
  lost its index-time routing when the trackers were split out of the Solr webapp: no
  tracker sends a `ShardState`, no document router remains, and the `shard.method` key
  still present in `solrcore.properties` is inert. The surrounding plumbing and the
  distributed **query** path are intact, so restoring it is a bounded piece of work.
  SolrCloud is a separate matter — this distribution has no ZooKeeper, no configset and no
  `CloudSolrClient` — and the two models are mutually exclusive, since each puts a
  different authority in charge of document placement.
- **FINGERPRINT search does not return results.** The query side is complete, but no
  `MINHASH` field is written at index time since the trackers moved out. Planned as part of
  tracker-side content enrichment, disabled by default.

[1.0.0]: https://gitlab.com/pristy-oss/pristy-search-services/-/releases/1.0.0
