package am.ik.kagami.publish;

import am.ik.kagami.KagamiProperties;
import am.ik.kagami.KagamiProperties.Publish;
import am.ik.kagami.KagamiProperties.PublishTarget;
import am.ik.kagami.storage.StorageService;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Accepts bundles, applies the supersede rules and exposes job operations to the web
 * layer.
 * <p>
 * Acceptance is serialized in-process so that sequence allocation and the owner check are
 * consistent on a single instance. The egress work itself runs asynchronously in
 * {@link PublishWorker}.
 */
@Service
public class PublishService {

	private static final Logger logger = LoggerFactory.getLogger(PublishService.class);

	private static final String DEFAULT_PUBLISHING_TYPE = "AUTOMATIC";

	private static final String DEFAULT_DEPLOYMENT_NAME = "Deployment";

	private final KagamiProperties properties;

	private final StorageService storageService;

	private final PublishJobStore store;

	private final BundleInspector inspector;

	private final PublishWorker worker;

	private final InstantSource clock;

	private final Object acceptanceLock = new Object();

	public PublishService(KagamiProperties properties, StorageService storageService, PublishJobStore store,
			BundleInspector inspector, PublishWorker worker, InstantSource clock) {
		this.properties = properties;
		this.storageService = storageService;
		this.store = store;
		this.inspector = inspector;
		this.worker = worker;
		this.clock = clock;
	}

	/**
	 * Whether the publisher endpoints are configured.
	 * @return {@code true} if at least one target exists
	 */
	public boolean enabled() {
		return this.properties.publish().enabled();
	}

	/**
	 * Accept a bundle and create or reuse a publish job.
	 * @param data the bundle content
	 * @param name the deployment name, or {@code null} for the default
	 * @param publishingType the publishing type, or {@code null} for the default
	 * @param tokenNamespaces the group ID prefixes the token permits, empty for no
	 * per-token restriction
	 * @return the job
	 */
	public PublishJob accept(InputStream data, @Nullable String name, @Nullable String publishingType,
			List<String> tokenNamespaces) {
		Publish publish = this.properties.publish();
		Map.Entry<String, PublishTarget> entry = firstTarget(publish);
		String targetId = entry.getKey();
		PublishTarget target = entry.getValue();
		Path temp = createTempFile();
		try {
			MessageDigest digest = BundleInspector.sha256Digest();
			try (InputStream inputStream = new DigestInputStream(data, digest)) {
				Files.copy(inputStream, temp, StandardCopyOption.REPLACE_EXISTING);
			}
			String sha256 = HexFormat.of().formatHex(digest.digest());
			Set<Gav> gavs;
			try {
				gavs = this.inspector.extractGavs(temp);
			}
			catch (ZipException e) {
				throw new PublishRejectedException(HttpStatus.BAD_REQUEST, "Bundle is not a valid zip file");
			}
			if (gavs.isEmpty()) {
				throw new PublishRejectedException(HttpStatus.BAD_REQUEST,
						"Bundle contains no Maven coordinates in the standard layout");
			}
			validateNamespaces(gavs, target, tokenNamespaces);
			return acceptNewJob(temp, sha256, gavs, targetId, name, publishingType);
		}
		catch (IOException e) {
			throw new UncheckedIOException("Failed to read the deployment bundle", e);
		}
		finally {
			deleteQuietly(temp);
		}
	}

	private PublishJob acceptNewJob(Path bundle, String sha256, Set<Gav> gavs, String targetId, @Nullable String name,
			@Nullable String publishingType) throws IOException {
		synchronized (this.acceptanceLock) {
			Optional<PublishJob> existing = this.store.findBySha(sha256);
			if (existing.isPresent()) {
				return existing.get();
			}
			List<PublishJob> supersedable = planSupersede(gavs);
			String jobId = UUID.randomUUID().toString();
			Instant now = this.clock.instant();
			String deploymentName = StringUtils.hasText(name) ? name : DEFAULT_DEPLOYMENT_NAME;
			String type = StringUtils.hasText(publishingType) ? publishingType : DEFAULT_PUBLISHING_TYPE;
			try (InputStream inputStream = Files.newInputStream(bundle)) {
				this.storageService.store(PublishStorage.bundle(jobId), inputStream);
			}
			PublishJob job = PublishJob.builder()
				.id(jobId)
				.sequence(this.store.nextSequence())
				.state(PublishState.QUEUED)
				.bundleSha256(sha256)
				.gavs(gavs)
				.targetId(targetId)
				.name(deploymentName)
				.publishingType(type)
				.createdAt(now)
				.updatedAt(now)
				.build();
			this.store.save(job);
			for (PublishJob owner : supersedable) {
				this.store.save(PublishStateMachine.apply(owner, PublishEvent.SUPERSEDED, now)
					.withError("Superseded by " + jobId, now));
				owner.gavs().forEach(gav -> this.store.releaseOwner(gav, owner.id()));
				deleteBundleQuietly(owner.id());
			}
			gavs.forEach(gav -> this.store.assignOwner(gav, jobId));
			this.worker.enqueue(jobId);
			return job;
		}
	}

	private List<PublishJob> planSupersede(Set<Gav> gavs) {
		List<PublishJob> result = new ArrayList<>();
		for (Gav gav : gavs) {
			PublishJob owner = this.store.gavOwner(gav).orElse(null);
			if (owner == null) {
				continue;
			}
			switch (PublishStateMachine.supersedeOutcome(owner.state())) {
				case NONE -> {
					continue;
				}
				case ALREADY_PUBLISHED -> throw new PublishRejectedException(HttpStatus.CONFLICT,
						"%s is already published and cannot be overwritten".formatted(gav.coordinates()));
				case IN_FLIGHT -> throw new PublishRejectedException(HttpStatus.CONFLICT,
						"%s is publishing; retry after the publish completes".formatted(gav.coordinates()));
				case SUPERSEDE -> {
					if (!gavs.containsAll(owner.gavs())) {
						throw new PublishRejectedException(HttpStatus.CONFLICT,
								"The bundle partially overlaps an active deployment (%s); the newer bundle must contain every coordinate of it"
									.formatted(owner.gavs()));
					}
					if (!result.contains(owner)) {
						result.add(owner);
					}
				}
			}
		}
		return result;
	}

	private static void validateNamespaces(Set<Gav> gavs, PublishTarget target, List<String> tokenNamespaces) {
		List<String> targetNamespaces = target.allowedNamespaces();
		for (Gav gav : gavs) {
			if (!targetNamespaces.isEmpty() && targetNamespaces.stream().noneMatch(gav::isWithin)) {
				throw new PublishRejectedException(HttpStatus.FORBIDDEN,
						"The group ID %s is not in the allowed namespaces".formatted(gav.groupId()));
			}
			if (!tokenNamespaces.isEmpty() && tokenNamespaces.stream().noneMatch(gav::isWithin)) {
				throw new PublishRejectedException(HttpStatus.FORBIDDEN,
						"The group ID %s is not in the namespaces granted to the token".formatted(gav.groupId()));
			}
		}
	}

	/**
	 * Find a job or fail with {@code 404}.
	 * @param id the job id
	 * @return the job
	 */
	public PublishJob job(String id) {
		return this.store.find(id)
			.orElseThrow(() -> new PublishRejectedException(HttpStatus.NOT_FOUND, "Unknown deployment id: " + id));
	}

	/**
	 * Request publishing of a validated deployment.
	 * @param id the job id
	 */
	public void publish(String id) {
		PublishJob job = job(id);
		switch (PublishStateMachine.publishRequestOutcome(job.state())) {
			case ALREADY_PUBLISHED -> {
				return;
			}
			case IN_PROGRESS -> this.worker.enqueue(id);
			case ACCEPTED -> {
				this.store.save(PublishStateMachine.apply(job, PublishEvent.PUBLISH_REQUESTED, this.clock.instant()));
				this.worker.enqueue(id);
			}
			case REJECTED -> throw new PublishRejectedException(HttpStatus.CONFLICT,
					"Deployment is not validated; current state is " + job.state());
		}
	}

	/**
	 * Delete an unpublished deployment.
	 * @param id the job id
	 */
	public void delete(String id) {
		PublishJob job = job(id);
		if (!PublishStateMachine.isDeletable(job.state())) {
			throw new PublishRejectedException(HttpStatus.CONFLICT,
					"Deployment can no longer be deleted; current state is " + job.state());
		}
		this.worker.delete(id);
	}

	/**
	 * Whether a coordinate has been published by this proxy.
	 * @param gav the coordinate
	 * @return {@code true} if a published job owns the coordinate
	 */
	public boolean isPublished(Gav gav) {
		return this.store.findPublished(gav).isPresent();
	}

	private static Map.Entry<String, PublishTarget> firstTarget(Publish publish) {
		if (!publish.enabled()) {
			throw new PublishRejectedException(HttpStatus.NOT_FOUND, "The publisher proxy is not configured");
		}
		return publish.targets().entrySet().iterator().next();
	}

	private static Path createTempFile() {
		try {
			return Files.createTempFile("kagami-publish-", ".zip");
		}
		catch (IOException e) {
			throw new UncheckedIOException("Failed to create a temporary bundle file", e);
		}
	}

	private static void deleteQuietly(Path path) {
		try {
			Files.deleteIfExists(path);
		}
		catch (IOException ignored) {
		}
	}

	private void deleteBundleQuietly(String jobId) {
		try {
			this.storageService.deleteFile(PublishStorage.bundle(jobId));
		}
		catch (IOException e) {
			logger.warn("Failed to delete the bundle of superseded job {}", jobId, e);
		}
	}

}
