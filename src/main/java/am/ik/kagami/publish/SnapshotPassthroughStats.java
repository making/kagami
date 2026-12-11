package am.ik.kagami.publish;

import java.time.Instant;
import java.time.InstantSource;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * Counters for the SNAPSHOT passthrough.
 * <p>
 * SNAPSHOT deploys are streamed to the upstream and never become jobs, so the
 * administration UI has no job row to show for them. These counters give the passthrough
 * at least the same visibility.
 */
@Component
public class SnapshotPassthroughStats {

	private final InstantSource clock;

	private final AtomicLong uploads = new AtomicLong();

	private final AtomicLong failures = new AtomicLong();

	private volatile @Nullable Instant lastUploadAt;

	public SnapshotPassthroughStats(InstantSource clock) {
		this.clock = clock;
	}

	/**
	 * Record a {@code PUT} that the upstream accepted.
	 */
	public void recordUpload() {
		this.uploads.incrementAndGet();
		this.lastUploadAt = this.clock.instant();
	}

	/**
	 * Record a {@code PUT} that the upstream rejected or that could not reach it.
	 */
	public void recordFailure() {
		this.failures.incrementAndGet();
	}

	/**
	 * The number of accepted {@code PUT} requests since startup.
	 * @return the upload count
	 */
	public long uploads() {
		return this.uploads.get();
	}

	/**
	 * The number of {@code PUT} requests that failed upstream since startup.
	 * @return the failure count
	 */
	public long failures() {
		return this.failures.get();
	}

	/**
	 * When the last accepted upload happened.
	 * @return the instant, or {@code null} when nothing has been uploaded yet
	 */
	public @Nullable Instant lastUploadAt() {
		return this.lastUploadAt;
	}

}
