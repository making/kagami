package am.ik.kagami.publish;

/**
 * The events that move a publish job through its lifecycle.
 * <p>
 * The events are the vocabulary of {@link PublishStateMachine}; handlers only decide
 * which event occurred, never which state to store.
 */
public enum PublishEvent {

	/** The egress worker starts uploading the bundle. */
	UPLOAD_STARTED,

	/** The upstream accepted the bundle and returned a deployment id. */
	UPLOAD_SUCCEEDED,

	/** The upload has to be attempted again, e.g. after a retryable error. */
	UPLOAD_RETRY_REQUESTED,

	/** The upstream reports that validation is running. */
	VALIDATION_STARTED,

	/** The upstream finished validation successfully. */
	VALIDATION_SUCCEEDED,

	/** A client asked to publish a validated deployment. */
	PUBLISH_REQUESTED,

	/** The publish call is started, or the upstream already reports publishing. */
	PUBLISH_STARTED,

	/** The upstream finished publishing. */
	PUBLISH_SUCCEEDED,

	/** The job failed permanently. */
	FAILED,

	/** A newer deployment took over every coordinate of the job. */
	SUPERSEDED,

	/** The client deleted an unpublished deployment. */
	DELETED

}
