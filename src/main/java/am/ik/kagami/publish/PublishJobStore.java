package am.ik.kagami.publish;

import java.util.List;
import java.util.Optional;

/**
 * Durable storage of publish jobs and of the coordinate owner map.
 * <p>
 * The interface exists so that the single-instance implementation can later be replaced
 * by a shared store with atomic sequence allocation and compare-and-set on the owner map.
 */
public interface PublishJobStore {

	/**
	 * Find a job by its synthetic id.
	 * @param id the job id
	 * @return the job, or empty if it does not exist
	 */
	Optional<PublishJob> find(String id);

	/**
	 * All known jobs, ordered by sequence.
	 * @return the jobs
	 */
	List<PublishJob> findAll();

	/**
	 * The job with the given bundle digest and the highest sequence.
	 * @param bundleSha256 the bundle digest
	 * @return the job, or empty if the digest is unknown
	 */
	Optional<PublishJob> findBySha(String bundleSha256);

	/**
	 * Find the job that currently owns a coordinate.
	 * @param gav the coordinate
	 * @return the owning job, or empty if no live job owns it
	 */
	Optional<PublishJob> gavOwner(Gav gav);

	/**
	 * The job that published a coordinate.
	 * @param gav the coordinate
	 * @return the published job, or empty if the coordinate is not published
	 */
	Optional<PublishJob> findPublished(Gav gav);

	/**
	 * Save a job, replacing any earlier copy.
	 * @param job the job
	 */
	void save(PublishJob job);

	/**
	 * Save a job and return the same instance.
	 * @param job the job
	 * @return the saved job
	 */
	default PublishJob saveAndReturn(PublishJob job) {
		save(job);
		return job;
	}

	/**
	 * Remove a job record. The caller removes the bundle separately.
	 * @param id the job id
	 */
	void remove(String id);

	/**
	 * Assign the owner of a coordinate.
	 * @param gav the coordinate
	 * @param jobId the owning job id
	 */
	void assignOwner(Gav gav, String jobId);

	/**
	 * Release a coordinate when the given job still owns it.
	 * @param gav the coordinate
	 * @param jobId the owning job id
	 */
	void releaseOwner(Gav gav, String jobId);

	/**
	 * Allocate the next monotonic sequence number.
	 * @return the sequence number
	 */
	long nextSequence();

}
