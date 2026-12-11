package am.ik.kagami.publish;

import am.ik.kagami.KagamiProperties;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Collects a read-only snapshot of the publisher proxy for the administration UI.
 * <p>
 * It only reads the job store, the worker queue and the rate limiters, so rendering the
 * page never changes a job or consumes a rate-limit token.
 */
@Service
public class PublishStatusService {

	private static final int SHORT_ID_LENGTH = 8;

	/** The page is polled every few seconds, so the table keeps the newest rows only. */
	private static final int MAX_JOB_ROWS = 100;

	private final KagamiProperties properties;

	private final PublishJobStore store;

	private final PublishWorker worker;

	private final SnapshotPassthroughStats snapshotStats;

	private final InstantSource clock;

	public PublishStatusService(KagamiProperties properties, PublishJobStore store, PublishWorker worker,
			SnapshotPassthroughStats snapshotStats, InstantSource clock) {
		this.properties = properties;
		this.store = store;
		this.worker = worker;
		this.snapshotStats = snapshotStats;
		this.clock = clock;
	}

	/**
	 * Take a snapshot of the publisher state.
	 * @return the status snapshot
	 */
	public PublishStatus status() {
		KagamiProperties.Publish publish = this.properties.publish();
		List<PublishJob> jobs = this.store.findAll();
		Instant now = this.clock.instant();
		Map<PublishState, Long> jobsByState = new EnumMap<>(PublishState.class);
		for (PublishState state : PublishState.values()) {
			jobsByState.put(state, 0L);
		}
		Instant oldestQueued = null;
		for (PublishJob job : jobs) {
			jobsByState.merge(job.state(), 1L, Long::sum);
			if (job.state() == PublishState.QUEUED
					&& (oldestQueued == null || job.updatedAt().isBefore(oldestQueued))) {
				oldestQueued = job.updatedAt();
			}
		}
		Duration oldestQueuedAge = oldestQueued == null ? Duration.ZERO
				: nonNegative(Duration.between(oldestQueued, now));
		List<PublishStatus.JobRow> rows = jobs.stream()
			.sorted(Comparator.comparingLong(PublishJob::sequence).reversed())
			.limit(MAX_JOB_ROWS)
			.map(PublishStatusService::jobRow)
			.toList();
		PublishStatus.SnapshotStatus snapshot = new PublishStatus.SnapshotStatus(this.snapshotStats.uploads(),
				this.snapshotStats.failures(), this.snapshotStats.lastUploadAt());
		return new PublishStatus(publish.enabled(), List.copyOf(publish.targets().keySet()), this.worker.queueDepth(),
				oldestQueuedAge, Collections.unmodifiableMap(jobsByState), this.worker.retries429(),
				this.worker.retries503(), this.worker.rateStatuses(), snapshot, rows, jobs.size());
	}

	private static PublishStatus.JobRow jobRow(PublishJob job) {
		String id = job.id();
		String shortId = id.length() <= SHORT_ID_LENGTH ? id : id.substring(0, SHORT_ID_LENGTH);
		List<String> gavs = job.gavs().stream().sorted().map(Gav::coordinates).toList();
		return new PublishStatus.JobRow(id, shortId, job.state().name(), job.targetId(), gavs, job.attempts(),
				job.lastError(), job.updatedAt());
	}

	private static Duration nonNegative(Duration duration) {
		return duration.isNegative() ? Duration.ZERO : duration;
	}

}
