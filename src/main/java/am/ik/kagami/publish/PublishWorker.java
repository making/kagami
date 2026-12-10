package am.ik.kagami.publish;

import am.ik.kagami.KagamiProperties;
import am.ik.kagami.KagamiProperties.PublishTarget;
import am.ik.kagami.storage.StorageService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

/**
 * The egress worker that performs upstream uploads, status polling and publishing.
 * <p>
 * A single worker thread processes one job at a time. A retryable failure releases the
 * thread and reschedules the job, so a long backoff does not block other jobs. Before and
 * after every upstream call the worker checks that it still owns every coordinate; a
 * newer deployment that took over makes the worker stop without further requests.
 */
@Component
public class PublishWorker {

	private static final Logger logger = LoggerFactory.getLogger(PublishWorker.class);

	private final KagamiProperties properties;

	private final PublishJobStore store;

	private final StorageService storageService;

	private final InstantSource clock;

	private final Map<String, CentralPublisher> clients = new ConcurrentHashMap<>();

	private final Map<String, PublishTarget> targets = new ConcurrentHashMap<>();

	private final Map<String, PublishRateLimiter> rateLimiters = new ConcurrentHashMap<>();

	private final BlockingQueue<String> queue = new LinkedBlockingQueue<>();

	private final AtomicLong retries429 = new AtomicLong();

	private final AtomicLong retries503 = new AtomicLong();

	private final ExecutorService workerExecutor = Executors
		.newSingleThreadExecutor(Thread.ofVirtual().name("kagami-publish-worker").factory());

	private final ScheduledExecutorService retryScheduler = Executors
		.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("kagami-publish-retry").factory());

	private volatile boolean running;

	public PublishWorker(KagamiProperties properties, PublishJobStore store, StorageService storageService,
			InstantSource clock, RestClientCentralPublisher publisherFactory) {
		this.properties = properties;
		this.store = store;
		this.storageService = storageService;
		this.clock = clock;
		properties.publish().targets().forEach((id, target) -> {
			this.targets.put(id, target);
			this.clients.put(id, publisherFactory.create(target));
			this.rateLimiters.put(id, new PublishRateLimiter(target.rate(), clock));
		});
	}

	@PostConstruct
	void start() {
		if (!this.properties.publish().enabled()) {
			return;
		}
		this.running = true;
		for (PublishJob job : this.store.findAll()) {
			requeue(job);
		}
		this.workerExecutor.submit(this::loop);
	}

	@PreDestroy
	void stop() {
		this.running = false;
		this.workerExecutor.shutdownNow();
		this.retryScheduler.shutdownNow();
	}

	private void requeue(PublishJob job) {
		if (PublishStateMachine.action(job.state()) != PublishAction.NONE) {
			enqueue(job.id());
		}
	}

	/**
	 * Add a job to the worker queue unless it is already pending.
	 * @param jobId the job id
	 */
	public void enqueue(String jobId) {
		if (!this.queue.contains(jobId)) {
			this.queue.add(jobId);
		}
	}

	/**
	 * The number of job ids waiting in the worker queue. Jobs scheduled for a retry and
	 * jobs being processed are not part of this count.
	 * @return the queue depth
	 */
	public int queueDepth() {
		return this.queue.size();
	}

	/**
	 * The number of {@code 429} responses received since startup.
	 * @return the count
	 */
	public long retries429() {
		return this.retries429.get();
	}

	/**
	 * The number of {@code 503} responses received since startup.
	 * @return the count
	 */
	public long retries503() {
		return this.retries503.get();
	}

	/**
	 * A read-only view of the adaptive rate of every configured target.
	 * @return the rate status by target id
	 */
	public Map<String, PublishStatus.RateStatus> rateStatuses() {
		Map<String, PublishStatus.RateStatus> statuses = new LinkedHashMap<>();
		this.rateLimiters.forEach((targetId, limiter) -> statuses.put(targetId,
				new PublishStatus.RateStatus(limiter.effectivePermitsPerMinute(), limiter.nextPermitIn())));
		return Collections.unmodifiableMap(statuses);
	}

	/**
	 * Delete an unpublished upstream deployment and close the job.
	 * @param jobId the job id
	 */
	public void delete(String jobId) {
		PublishJob job = this.store.find(jobId).orElse(null);
		if (job == null) {
			return;
		}
		if (job.centralDeploymentId() != null) {
			CentralPublisher client = this.clients.get(job.targetId());
			if (client != null) {
				deleteDeployment(client, job.centralDeploymentId(), job);
			}
		}
		PublishJob deleted = PublishStateMachine.apply(job, PublishEvent.DELETED, now());
		if (deleted != job) {
			this.store.save(deleted.withError("Deployment was deleted by the client", now()));
			job.gavs().forEach(gav -> this.store.releaseOwner(gav, job.id()));
		}
	}

	private void loop() {
		while (this.running) {
			try {
				String jobId = this.queue.poll(1, TimeUnit.SECONDS);
				if (jobId != null) {
					process(jobId);
				}
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return;
			}
			catch (RuntimeException e) {
				logger.warn("Publish worker failed to process a job", e);
			}
		}
	}

	private void process(String jobId) {
		PublishJob job = this.store.find(jobId).orElse(null);
		if (job == null || PublishStateMachine.isTerminal(job.state())) {
			return;
		}
		switch (PublishStateMachine.action(job.state())) {
			case UPLOAD -> upload(job);
			case POLL_VALIDATION -> awaitValidation(job);
			case PUBLISH_IF_AUTO -> {
				if (autoPublish(job)) {
					publish(job);
				}
			}
			case PUBLISH -> publish(job);
			case NONE -> {
			}
		}
	}

	private void upload(PublishJob job) {
		if (!owns(job)) {
			supersede(job);
			return;
		}
		CentralPublisher client = this.clients.get(job.targetId());
		PublishTarget target = this.targets.get(job.targetId());
		if (client == null || target == null) {
			fail(job, "Unknown publish target: " + job.targetId());
			return;
		}
		awaitPermit(job.targetId());
		job = reload(job);
		if (job == null || !owns(job)) {
			if (job != null) {
				supersede(job);
			}
			return;
		}
		Optional<Resource> bundle = this.storageService.retrieve(PublishStorage.bundle(job.id()));
		if (bundle.isEmpty()) {
			fail(job, "Bundle is missing");
			return;
		}
		job = this.store.saveAndReturn(PublishStateMachine.apply(job, PublishEvent.UPLOAD_STARTED, now()));
		try {
			String deploymentId = client.upload(bundle.get(), job.name(), job.publishingType());
			rateLimiter(job.targetId()).onSuccess();
			job = this.store.saveAndReturn(PublishStateMachine.apply(job.withDeploymentId(deploymentId, now()),
					PublishEvent.UPLOAD_SUCCEEDED, now()));
			if (!owns(job)) {
				deleteDeployment(client, deploymentId, job);
				supersede(job);
				return;
			}
			awaitValidation(job);
		}
		catch (CentralPublishException e) {
			handleUploadFailure(job, e);
		}
	}

	private void awaitValidation(PublishJob job) {
		job = reload(job);
		if (job == null || PublishStateMachine.isTerminal(job.state())) {
			return;
		}
		if (job.centralDeploymentId() == null) {
			if (!owns(job)) {
				supersede(job);
				return;
			}
			// The upload result was lost; start over with a fresh upload.
			this.store.save(PublishStateMachine.apply(job, PublishEvent.UPLOAD_RETRY_REQUESTED, now()));
			enqueue(job.id());
			return;
		}
		CentralPublisher client = this.clients.get(job.targetId());
		if (client == null) {
			fail(job, "Unknown publish target: " + job.targetId());
			return;
		}
		if (!owns(job)) {
			deleteDeployment(client, job.centralDeploymentId(), job);
			supersede(job);
			return;
		}
		CentralDeploymentStatus status;
		try {
			status = client.status(job.centralDeploymentId());
		}
		catch (CentralPublishException e) {
			retryOrFail(job, e);
			return;
		}
		PublishEvent event = PublishStateMachine.eventFor(status.state());
		if (event == null) {
			// PENDING and unknown states carry no transition; poll again later.
			schedule(job.id(), this.properties.publish().pollInterval());
			return;
		}
		switch (event) {
			case FAILED -> {
				fail(job, errorSummary(status));
				return;
			}
			case VALIDATION_SUCCEEDED -> {
				job = this.store.saveAndReturn(PublishStateMachine.apply(job, event, now()));
				if (autoPublish(job)) {
					publish(job);
				}
				return;
			}
			case PUBLISH_STARTED -> {
				job = this.store.saveAndReturn(PublishStateMachine.apply(job, event, now()));
				awaitPublished(job);
				return;
			}
			case PUBLISH_SUCCEEDED -> {
				published(job);
				return;
			}
			case VALIDATION_STARTED -> {
				PublishJob validating = PublishStateMachine.apply(job, event, now());
				if (validating != job) {
					this.store.save(validating);
				}
			}
			default -> {
			}
		}
		// Poll again later instead of sleeping here, so one validating deployment does
		// not
		// block the uploads of every other queued job.
		schedule(job.id(), this.properties.publish().pollInterval());
	}

	private void publish(PublishJob job) {
		job = reload(job);
		if (job == null || PublishStateMachine.isTerminal(job.state())) {
			return;
		}
		if (!owns(job)) {
			supersede(job);
			return;
		}
		CentralPublisher client = this.clients.get(job.targetId());
		if (client == null) {
			fail(job, "Unknown publish target: " + job.targetId());
			return;
		}
		if (job.centralDeploymentId() == null) {
			fail(job, "Deployment id is missing");
			return;
		}
		CentralDeploymentStatus status;
		try {
			status = client.status(job.centralDeploymentId());
		}
		catch (CentralPublishException e) {
			retryOrFail(job, e);
			return;
		}
		if (status.state() == CentralDeploymentState.PUBLISHED) {
			published(job);
			return;
		}
		if (status.state() == CentralDeploymentState.FAILED) {
			fail(job, errorSummary(status));
			return;
		}
		boolean alreadyPublishing = status.state() == CentralDeploymentState.PUBLISHING;
		if (!alreadyPublishing) {
			// The publish call is the commit point: re-check ownership immediately before
			// it so that a deployment superseded meanwhile is never published. The job is
			// moved to PUBLISHING before the call so that acceptance rejects a concurrent
			// deployment for the same coordinates.
			job = reload(job);
			if (job == null || PublishStateMachine.isTerminal(job.state())) {
				return;
			}
			if (!owns(job)) {
				supersede(job);
				return;
			}
		}
		job = this.store.saveAndReturn(PublishStateMachine.apply(job, PublishEvent.PUBLISH_STARTED, now()));
		if (!alreadyPublishing) {
			try {
				client.publish(job.centralDeploymentId());
				rateLimiter(job.targetId()).onSuccess();
			}
			catch (CentralPublishException e) {
				retryOrFail(job, e);
				return;
			}
		}
		awaitPublished(job);
	}

	private void awaitPublished(PublishJob job) {
		job = reload(job);
		if (job == null || PublishStateMachine.isTerminal(job.state())) {
			return;
		}
		if (job.centralDeploymentId() == null) {
			fail(job, "Deployment id is missing");
			return;
		}
		CentralPublisher client = this.clients.get(job.targetId());
		if (client == null) {
			fail(job, "Unknown publish target: " + job.targetId());
			return;
		}
		if (!owns(job)) {
			supersede(job);
			return;
		}
		CentralDeploymentStatus status;
		try {
			status = client.status(job.centralDeploymentId());
		}
		catch (CentralPublishException e) {
			retryOrFail(job, e);
			return;
		}
		PublishEvent event = PublishStateMachine.eventFor(status.state());
		if (event == PublishEvent.PUBLISH_SUCCEEDED) {
			published(job);
			return;
		}
		if (event == PublishEvent.FAILED) {
			fail(job, errorSummary(status));
			return;
		}
		schedule(job.id(), this.properties.publish().pollInterval());
	}

	/**
	 * Handle a failure of the upload call. A retry restarts from {@code QUEUED}; a
	 * permanent rejection is reconciled against the upstream published state before the
	 * job is failed, because an ambiguous upload may already exist upstream.
	 */
	private void handleUploadFailure(PublishJob job, CentralPublishException e) {
		PublishJob current = reload(job);
		if (current == null || PublishStateMachine.isTerminal(current.state())) {
			return;
		}
		if (!owns(current)) {
			supersede(current);
			return;
		}
		if (!e.retryable()) {
			if (isPublishedUpstream(current)) {
				published(current);
			}
			else {
				fail(current, message(e));
			}
			return;
		}
		PublishJob retryJob = countAttempt(current, e);
		if (retryJob == null) {
			return;
		}
		this.store.save(PublishStateMachine.apply(retryJob, PublishEvent.UPLOAD_RETRY_REQUESTED, now()));
		schedule(retryJob.id(), backoff(retryJob, e));
	}

	/**
	 * Handle a failure of a status or publish call. A retry keeps the current state
	 * because the deployment already exists upstream. A permanent failure is reconciled
	 * against the upstream published state before the job is failed.
	 */
	private void retryOrFail(PublishJob job, CentralPublishException e) {
		PublishJob current = reload(job);
		if (current == null || PublishStateMachine.isTerminal(current.state())) {
			return;
		}
		if (!owns(current)) {
			supersede(current);
			return;
		}
		if (!e.retryable()) {
			if (isPublishedUpstream(current)) {
				published(current);
			}
			else {
				fail(current, message(e));
			}
			return;
		}
		PublishJob retryJob = countAttempt(current, e);
		if (retryJob == null) {
			return;
		}
		this.store.save(retryJob);
		schedule(retryJob.id(), backoff(retryJob, e));
	}

	/**
	 * Count a retryable attempt, honouring the target's limit and throttling the target
	 * bucket on {@code 429}.
	 * @param job the current job
	 * @param e the failure
	 * @return the job with the incremented attempt, or {@code null} when the limit is
	 * reached and the job has been failed
	 */
	private @Nullable PublishJob countAttempt(PublishJob job, CentralPublishException e) {
		if (e.statusCode() == 429) {
			this.retries429.incrementAndGet();
			rateLimiter(job.targetId()).onThrottled();
		}
		else if (e.statusCode() == 503) {
			this.retries503.incrementAndGet();
		}
		PublishTarget target = this.targets.get(job.targetId());
		int maxAttempts = target == null ? 0 : target.retry().maxAttempts();
		int attempts = job.attempts() + 1;
		if (target == null || attempts >= maxAttempts) {
			fail(job, "Retry limit reached: " + message(e));
			return null;
		}
		return job.withAttempt(attempts, message(e), now());
	}

	private Duration backoff(PublishJob job, CentralPublishException e) {
		PublishTarget target = this.targets.get(job.targetId());
		if (target == null) {
			return this.properties.publish().pollInterval();
		}
		Duration maxDelay = target.retry().maxDelay();
		long multiplier = 1L << Math.min(job.attempts(), 20);
		Duration base = target.retry().initialDelay().multipliedBy(multiplier);
		if (base.compareTo(maxDelay) > 0) {
			base = maxDelay;
		}
		Duration jitter = Duration.ofMillis(ThreadLocalRandom.current().nextLong(Math.max(1, base.toMillis()) + 1));
		Duration retryAfter = e.retryAfter();
		if (retryAfter != null && retryAfter.compareTo(jitter) > 0) {
			jitter = retryAfter;
		}
		return jitter;
	}

	private boolean isPublishedUpstream(PublishJob job) {
		CentralPublisher client = this.clients.get(job.targetId());
		if (client == null) {
			return false;
		}
		for (Gav gav : job.gavs()) {
			try {
				if (!client.published(gav)) {
					return false;
				}
			}
			catch (CentralPublishException e) {
				logger.warn("Failed to reconcile the published state of {} for job {}", gav.coordinates(), job.id(), e);
				return false;
			}
		}
		return true;
	}

	private void awaitPermit(String targetId) {
		PublishRateLimiter rateLimiter = rateLimiter(targetId);
		Duration delay = rateLimiter.nextDelay();
		while (!delay.isZero() && this.running) {
			sleep(delay);
			delay = rateLimiter.nextDelay();
		}
	}

	private PublishRateLimiter rateLimiter(String targetId) {
		return this.rateLimiters.computeIfAbsent(targetId, key -> {
			PublishTarget target = this.targets.get(key);
			if (target == null) {
				throw new IllegalStateException("Unknown publish target: " + key);
			}
			return new PublishRateLimiter(target.rate(), this.clock);
		});
	}

	private boolean autoPublish(PublishJob job) {
		PublishTarget target = this.targets.get(job.targetId());
		return target != null && target.autoPublish();
	}

	private boolean owns(PublishJob job) {
		return job.gavs()
			.stream()
			.allMatch(gav -> this.store.gavOwner(gav).map(owner -> owner.id().equals(job.id())).orElse(false));
	}

	private @Nullable PublishJob reload(PublishJob job) {
		return this.store.find(job.id()).orElse(null);
	}

	private void published(PublishJob job) {
		PublishJob published = PublishStateMachine.apply(job, PublishEvent.PUBLISH_SUCCEEDED, now());
		if (published != job) {
			this.store.save(published);
			deleteBundle(job.id());
		}
	}

	private void supersede(PublishJob job) {
		PublishJob superseded = PublishStateMachine.apply(job, PublishEvent.SUPERSEDED, now())
			.withError("Superseded by a newer deployment", now());
		this.store.save(superseded);
		job.gavs().forEach(gav -> this.store.releaseOwner(gav, job.id()));
		deleteBundle(job.id());
	}

	private void fail(PublishJob job, String error) {
		PublishJob failed = PublishStateMachine.apply(job, PublishEvent.FAILED, now());
		if (failed != job) {
			this.store.save(failed.withError(error, now()));
			job.gavs().forEach(gav -> this.store.releaseOwner(gav, job.id()));
		}
	}

	private void deleteDeployment(CentralPublisher client, @Nullable String deploymentId, PublishJob job) {
		if (deploymentId == null) {
			return;
		}
		try {
			client.delete(deploymentId);
		}
		catch (CentralPublishException e) {
			logger.warn("Failed to delete upstream deployment {} of job {}", deploymentId, job.id(), e);
		}
	}

	private void deleteBundle(String jobId) {
		try {
			this.storageService.deleteFile(PublishStorage.bundle(jobId));
		}
		catch (java.io.IOException e) {
			logger.warn("Failed to delete bundle of job {}", jobId, e);
		}
	}

	private static String message(CentralPublishException e) {
		String message = e.getMessage();
		return message == null ? e.getClass().getSimpleName() : message;
	}

	private static String errorSummary(CentralDeploymentStatus status) {
		StringBuilder builder = new StringBuilder("Upstream validation failed");
		status.errorMap().forEach((category, messages) -> {
			builder.append("; ").append(category).append(": ").append(String.join(", ", messages));
		});
		return builder.toString();
	}

	private void schedule(String jobId, Duration delay) {
		this.retryScheduler.schedule(() -> enqueue(jobId), Math.max(0, delay.toMillis()), TimeUnit.MILLISECONDS);
	}

	private static void sleep(Duration duration) {
		try {
			Thread.sleep(duration.toMillis());
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	private Instant now() {
		return this.clock.instant();
	}

}
