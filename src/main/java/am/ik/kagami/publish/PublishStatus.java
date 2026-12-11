package am.ik.kagami.publish;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A read-only snapshot of the publisher proxy for the administration UI.
 *
 * @param enabled whether at least one publish target is configured
 * @param targets the configured target ids, in configuration order
 * @param queueDepth the number of job ids waiting in the worker queue
 * @param oldestQueuedAge how long the oldest queued job has been queued, zero when none
 * @param jobsByState the number of jobs per state
 * @param retries429 the number of {@code 429} responses since startup
 * @param retries503 the number of {@code 503} responses since startup
 * @param rates the adaptive rate of every configured target
 * @param snapshot the counters of the SNAPSHOT passthrough
 * @param jobs the jobs shown in the table, newest first
 * @param totalJobs the number of all jobs, including the ones not shown
 */
public record PublishStatus(boolean enabled, List<String> targets, int queueDepth, Duration oldestQueuedAge,
		Map<PublishState, Long> jobsByState, long retries429, long retries503, Map<String, RateStatus> rates,
		SnapshotStatus snapshot, List<JobRow> jobs, int totalJobs) {

	private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyy/M/d HH:mm:ss")
		.withZone(ZoneId.systemDefault());

	/**
	 * The target that receives uploads. The client protocol has no target selector, so
	 * the first configured target accepts every bundle.
	 * @return the first target id, or {@code "-"} when none is configured
	 */
	public String primaryTarget() {
		return this.targets.isEmpty() ? "-" : this.targets.get(0);
	}

	/**
	 * The configured target ids as a comma-separated label.
	 * @return the target label
	 */
	public String targetList() {
		return this.targets.isEmpty() ? "-" : String.join(", ", this.targets);
	}

	/**
	 * Whether at least one job is queued.
	 * @return {@code true} when a job is in the {@link PublishState#QUEUED} state
	 */
	public boolean hasQueuedJobs() {
		return this.jobsByState.getOrDefault(PublishState.QUEUED, 0L) > 0;
	}

	/**
	 * The age of the oldest queued job, or {@code none} when no job is queued.
	 * @return the formatted age
	 */
	public String oldestQueuedAgeLabel() {
		return hasQueuedJobs() ? durationLabel(this.oldestQueuedAge) : "none";
	}

	/**
	 * The job count of every state, in declaration order, including zero counts.
	 * @return the state counts
	 */
	public List<StateCount> stateCounts() {
		return Arrays.stream(PublishState.values())
			.map(state -> new StateCount(state.name(), this.jobsByState.getOrDefault(state, 0L)))
			.toList();
	}

	/**
	 * The adaptive rate of every target, formatted for display.
	 * @return the rate rows
	 */
	public List<RateRow> rateRows() {
		return this.rates.entrySet()
			.stream()
			.map(entry -> new RateRow(entry.getKey(), permitsLabel(entry.getValue().effectivePermitsPerMinute()),
					durationLabel(entry.getValue().nextPermitIn())))
			.toList();
	}

	/**
	 * Whether any job exists.
	 * @return {@code true} when the job list is not empty
	 */
	public boolean hasJobs() {
		return !this.jobs.isEmpty();
	}

	/**
	 * The label of the job table header, which mentions the cap when jobs are omitted.
	 * @return the job table label
	 */
	public String jobsLabel() {
		return this.totalJobs > this.jobs.size()
				? "latest %d of %d, newest first".formatted(this.jobs.size(), this.totalJobs) : "newest first";
	}

	private static String durationLabel(Duration duration) {
		long seconds = Math.max(0, duration.getSeconds());
		if (seconds < 60) {
			return seconds + "s";
		}
		long minutes = seconds / 60;
		long remainingSeconds = seconds % 60;
		if (minutes < 60) {
			return remainingSeconds == 0 ? minutes + "m" : minutes + "m " + remainingSeconds + "s";
		}
		long hours = minutes / 60;
		long remainingMinutes = minutes % 60;
		if (hours < 24) {
			return remainingMinutes == 0 ? hours + "h" : hours + "h " + remainingMinutes + "m";
		}
		long days = hours / 24;
		long remainingHours = hours % 24;
		return remainingHours == 0 ? days + "d" : days + "d " + remainingHours + "h";
	}

	private static String permitsLabel(double permitsPerMinute) {
		return permitsPerMinute == Math.rint(permitsPerMinute) ? Long.toString((long) permitsPerMinute)
				: String.format(Locale.ROOT, "%.1f", permitsPerMinute);
	}

	/**
	 * The adaptive rate of a target.
	 *
	 * @param effectivePermitsPerMinute the current effective rate
	 * @param nextPermitIn the wait until the next permit, zero when one is available
	 */
	public record RateStatus(double effectivePermitsPerMinute, Duration nextPermitIn) {
	}

	/**
	 * A job shown in the administration UI.
	 *
	 * @param id the full job id
	 * @param shortId the leading part of the id shown in the table
	 * @param state the lifecycle state name
	 * @param targetId the upstream target id
	 * @param gavs the coordinates of the bundle
	 * @param attempts the number of retryable upstream attempts
	 * @param lastError the latest error, or {@code null}
	 * @param updatedAt when the job was last updated
	 */
	public record JobRow(String id, String shortId, String state, String targetId, List<String> gavs, int attempts,
			@Nullable String lastError, Instant updatedAt) {

		/**
		 * The update time formatted for display.
		 * @return the formatted timestamp
		 */
		public String updatedAtLabel() {
			return TIMESTAMP.format(this.updatedAt);
		}

	}

	/**
	 * The counters of the SNAPSHOT passthrough, which never creates jobs.
	 *
	 * @param uploads accepted {@code PUT} requests since startup
	 * @param failures {@code PUT} requests that failed upstream since startup
	 * @param lastUploadAt when the last upload was accepted, or {@code null}
	 */
	public record SnapshotStatus(long uploads, long failures, @Nullable Instant lastUploadAt) {

		/**
		 * The last upload time formatted for display.
		 * @return the formatted timestamp, or {@code none} when nothing was uploaded
		 */
		public String lastUploadAtLabel() {
			return this.lastUploadAt == null ? "none" : TIMESTAMP.format(this.lastUploadAt);
		}

	}

	/**
	 * The number of jobs in one state.
	 *
	 * @param state the state name
	 * @param count the job count
	 */
	public record StateCount(String state, long count) {
	}

	/**
	 * A formatted rate row.
	 *
	 * @param targetId the target id
	 * @param permitsPerMinute the effective permits per minute
	 * @param nextPermitIn the wait until the next permit
	 */
	public record RateRow(String targetId, String permitsPerMinute, String nextPermitIn) {
	}

}
