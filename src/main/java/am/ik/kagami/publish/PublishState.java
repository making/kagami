package am.ik.kagami.publish;

/**
 * The lifecycle state of a publish job.
 * <p>
 * The states follow the acceptance and egress pipeline: a job is queued as soon as the
 * bundle has been persisted and advances while the upstream upload, validation and
 * publish calls run.
 */
public enum PublishState {

	/** Accepted and waiting for the egress worker. */
	QUEUED,

	/** The bundle is being uploaded to the upstream. */
	UPLOADING,

	/** The upstream accepted the bundle and returned a deployment id. */
	UPLOADED,

	/** The upstream is validating the deployment. */
	VALIDATING,

	/** The upstream accepted the deployment and it is ready to publish. */
	VALIDATED,

	/** The publish call has been sent or is in progress. */
	PUBLISHING,

	/** The deployment is published upstream. */
	PUBLISHED,

	/** A permanent failure, including validation errors. */
	FAILED,

	/** A newer deployment took over every coordinate of this job. */
	SUPERSEDED;

	/**
	 * Whether the job has reached a final state.
	 * @return {@code true} for {@link #PUBLISHED}, {@link #FAILED} and
	 * {@link #SUPERSEDED}
	 */
	public boolean terminal() {
		return this == PUBLISHED || this == FAILED || this == SUPERSEDED;
	}

	/**
	 * Whether a newer deployment may supersede the job without conflicting with an
	 * in-flight publish.
	 * @return {@code true} before the publish call has started
	 */
	public boolean supersedable() {
		return this == QUEUED || this == UPLOADING || this == UPLOADED || this == VALIDATING || this == VALIDATED;
	}

	/**
	 * Whether the job still occupies its coordinates in the owner map. A job in this
	 * state blocks another deployment of the same coordinate.
	 * @return {@code true} for the active, publishing and published states
	 */
	public boolean occupiesGav() {
		return supersedable() || this == PUBLISHING || this == PUBLISHED;
	}

	/**
	 * The {@code deploymentState} value reported to
	 * {@code central-publishing-maven-plugin}.
	 * @return the upstream-compatible state name
	 */
	public String deploymentState() {
		return switch (this) {
			case QUEUED, UPLOADING, UPLOADED -> "PENDING";
			case VALIDATING -> "VALIDATING";
			case VALIDATED -> "VALIDATED";
			case PUBLISHING -> "PUBLISHING";
			case PUBLISHED -> "PUBLISHED";
			case FAILED, SUPERSEDED -> "FAILED";
		};
	}

}
