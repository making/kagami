package am.ik.kagami.publish;

/**
 * The next step the egress worker must take for a job in a given state.
 * <p>
 * The mapping from state to action lives in {@link PublishStateMachine}, so the worker
 * dispatches on the action rather than on the state.
 */
public enum PublishAction {

	/** Upload the bundle to the upstream. */
	UPLOAD,

	/** Poll the upstream validation state. */
	POLL_VALIDATION,

	/** Publish a validated deployment if the target auto-publishes. */
	PUBLISH_IF_AUTO,

	/** Continue publishing or poll the upstream publish state. */
	PUBLISH,

	/** Nothing to do, including every terminal state. */
	NONE

}
