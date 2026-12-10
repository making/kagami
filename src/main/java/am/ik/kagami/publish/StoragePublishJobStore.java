package am.ik.kagami.publish;

import am.ik.kagami.storage.StorageEntry;
import am.ik.kagami.storage.StorageService;
import jakarta.annotation.PostConstruct;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * A {@link PublishJobStore} that keeps the index in memory and persists every job as a
 * JSON object in {@link StorageService}.
 * <p>
 * This implementation targets a single Kagami instance. The index is rebuilt from the
 * persisted job objects on startup. Multiple instances need a shared store with atomic
 * sequence allocation and compare-and-set on the owner map, which object storage alone
 * cannot provide.
 */
@Component
public class StoragePublishJobStore implements PublishJobStore {

	private static final Logger logger = LoggerFactory.getLogger(StoragePublishJobStore.class);

	private static final String JSON_SUFFIX = ".json";

	private final StorageService storageService;

	private final ObjectMapper objectMapper;

	private final ConcurrentMap<String, PublishJob> jobs = new ConcurrentHashMap<>();

	private final ConcurrentMap<Gav, String> owners = new ConcurrentHashMap<>();

	private final AtomicLong sequence = new AtomicLong();

	public StoragePublishJobStore(StorageService storageService, ObjectMapper objectMapper) {
		this.storageService = storageService;
		this.objectMapper = objectMapper;
	}

	@PostConstruct
	void load() {
		try {
			for (StorageEntry entry : this.storageService.list(PublishStorage.jobsRoot())) {
				if (entry.isFile() && entry.name().endsWith(JSON_SUFFIX)) {
					loadJob(entry.name().substring(0, entry.name().length() - JSON_SUFFIX.length()));
				}
			}
		}
		catch (IOException e) {
			logger.warn("Failed to list persisted publish jobs", e);
		}
		rebuildOwners();
	}

	private void loadJob(String id) {
		Optional<Resource> resource = this.storageService.retrieve(PublishStorage.job(id));
		if (resource.isEmpty()) {
			return;
		}
		try (InputStream inputStream = resource.get().getInputStream()) {
			PublishJob job = this.objectMapper.readValue(inputStream, PublishJob.class);
			this.jobs.put(job.id(), job);
			this.sequence.accumulateAndGet(job.sequence(), Math::max);
		}
		catch (IOException e) {
			logger.warn("Failed to read persisted publish job '{}'; ignoring it", id, e);
		}
	}

	private void rebuildOwners() {
		this.jobs.values().stream().sorted(Comparator.comparingLong(PublishJob::sequence)).forEach(job -> {
			if (PublishStateMachine.occupiesGav(job.state())) {
				job.gavs().forEach(gav -> this.owners.put(gav, job.id()));
			}
		});
	}

	@Override
	public Optional<PublishJob> find(String id) {
		return Optional.ofNullable(this.jobs.get(id));
	}

	@Override
	public List<PublishJob> findAll() {
		return this.jobs.values().stream().sorted(Comparator.comparingLong(PublishJob::sequence)).toList();
	}

	@Override
	public Optional<PublishJob> findBySha(String bundleSha256) {
		return this.jobs.values()
			.stream()
			.filter(job -> job.bundleSha256().equals(bundleSha256))
			.max(Comparator.comparingLong(PublishJob::sequence));
	}

	@Override
	public Optional<PublishJob> gavOwner(Gav gav) {
		String jobId = this.owners.get(gav);
		return jobId == null ? Optional.empty() : find(jobId);
	}

	@Override
	public Optional<PublishJob> findPublished(Gav gav) {
		return gavOwner(gav).filter(job -> job.state() == PublishState.PUBLISHED);
	}

	@Override
	public void save(PublishJob job) {
		// A terminal state is final. Refusing the write keeps a stale copy held by a
		// concurrent writer (for example a superseded job that was already polling) from
		// resurrecting a finished job.
		PublishJob stored = this.jobs.compute(job.id(), (id,
				previous) -> previous != null && PublishStateMachine.isTerminal(previous.state()) ? previous : job);
		if (stored != job) {
			return;
		}
		byte[] bytes = this.objectMapper.writeValueAsBytes(job);
		try {
			this.storageService.store(PublishStorage.job(job.id()), new ByteArrayInputStream(bytes));
		}
		catch (IOException e) {
			throw new UncheckedIOException("Failed to persist publish job " + job.id(), e);
		}
	}

	@Override
	public void remove(String id) {
		this.jobs.remove(id);
		this.owners.values().removeIf(id::equals);
		try {
			this.storageService.deleteFile(PublishStorage.job(id));
		}
		catch (IOException e) {
			logger.warn("Failed to delete persisted publish job '{}'", id, e);
		}
	}

	@Override
	public void assignOwner(Gav gav, String jobId) {
		this.owners.put(gav, jobId);
	}

	@Override
	public void releaseOwner(Gav gav, String jobId) {
		this.owners.remove(gav, jobId);
	}

	@Override
	public long nextSequence() {
		return this.sequence.incrementAndGet();
	}

}
