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
 * Purges the bundles of permanently failed jobs once their retention has elapsed.
 * <p>
 * Bundles of published and superseded jobs are deleted as soon as the job reaches the
 * terminal state. A failed bundle stays on disk for inspection for
 * {@code kagami.publish.targets.<id>.retention.failed-bundles}, 7 days by default.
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
		PublishTarget target = this.properties.publish().targets().values().iterator().next();
		Instant cutoff = this.clock.instant().minus(target.retention().failedBundles());
		for (PublishJob job : this.store.findAll()) {
			if (job.state() == PublishState.FAILED && job.updatedAt().isBefore(cutoff)) {
				deleteBundle(job);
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
