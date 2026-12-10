package am.ik.kagami.publish;

import am.ik.kagami.storage.ArtifactLocation;

/**
 * The storage locations of the publisher proxy.
 * <p>
 * Jobs and bundles live in their own repository ids, which are not configured as mirror
 * repositories and therefore are never served by the artifact controller.
 */
final class PublishStorage {

	static final String JOBS_REPOSITORY = "_publish-jobs";

	static final String BUNDLES_REPOSITORY = "_publish-bundles";

	private PublishStorage() {
	}

	static ArtifactLocation job(String jobId) {
		return new ArtifactLocation(JOBS_REPOSITORY, jobId + ".json");
	}

	static ArtifactLocation jobsRoot() {
		return ArtifactLocation.root(JOBS_REPOSITORY);
	}

	static ArtifactLocation bundle(String jobId) {
		return new ArtifactLocation(BUNDLES_REPOSITORY, jobId + ".zip");
	}

}
