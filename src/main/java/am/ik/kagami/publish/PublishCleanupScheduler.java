package am.ik.kagami.publish;

import am.ik.kagami.KagamiProperties;
import am.ik.kagami.KagamiProperties.PublishTarget;
import am.ik.kagami.storage.StorageService;
import java.io.IOException;
import java.time.Instant;
import java.time.InstantSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Purges the bundle and the job record of failed and superseded jobs once the target's
 * retention has elapsed.
 * <p>
 * Bundles of published and superseded jobs are deleted as soon as the job reaches the
 * terminal state. A failed bundle stays on disk for inspection for
 * {@code kagami.publish.targets.<id>.retention.failed-bundles}, 7 days by default.
 * Published jobs are kept because the coordinate owner map and the idempotency check need
 * them.
 */
@Component
public class PublishCleanupScheduler {

	private static final Logger logger = LoggerFactory.getLogger(PublishCleanupScheduler.class);

	private final KagamiProperties properties;

	private final PublishJobStore store;

	private final StorageService storageService;

	private final InstantSource clock;

	public PublishCleanupScheduler(KagamiProperties properties, PublishJobStore store, StorageService storageService,
			InstantSource clock) {
		this.properties = properties;
		this.store = store;
		this.storageService = storageService;
		this.clock = clock;
	}

	@Scheduled(fixedDelayString = "${kagami.publish.cleanup-interval:PT1H}")
	void purgeFailedBundles() {
		if (!this.properties.publish().enabled()) {
			return;
		}
		Instant now = this.clock.instant();
		for (PublishJob job : this.store.findAll()) {
			if (job.state() != PublishState.FAILED && job.state() != PublishState.SUPERSEDED) {
				continue;
			}
			PublishTarget target = this.properties.publish().targets().get(job.targetId());
			if (target == null) {
				continue;
			}
			Instant cutoff = now.minus(target.retention().failedBundles());
			if (job.updatedAt().isBefore(cutoff)) {
				deleteBundle(job);
				this.store.remove(job.id());
			}
		}
	}

	private void deleteBundle(PublishJob job) {
		try {
			this.storageService.deleteFile(PublishStorage.bundle(job.id()));
		}
		catch (IOException e) {
			logger.warn("Failed to purge the bundle of job {}", job.id(), e);
		}
	}

}
