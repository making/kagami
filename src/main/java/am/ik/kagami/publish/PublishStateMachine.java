package am.ik.kagami.publish;

import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The single authoritative definition of the publish job state transitions.
 * <p>
 * Handlers report {@link PublishEvent}s and receive the next job; they never choose a
 * target state themselves. The table below is therefore the complete specification of
 * which states a job can reach from which event, including the events that are only legal
 * while a deployment exists upstream.
 * <p>
 * A terminal state is final: applying any event to a terminal job returns the job
 * unchanged. A self-transition (for example {@code VALIDATING + VALIDATION_STARTED})
 * returns the job unchanged as well, so {@code updatedAt} only moves when the state does.
 */
public final class PublishStateMachine {

	private static final Map<PublishState, Map<PublishEvent, PublishState>> TRANSITIONS = transitions();

	private PublishStateMachine() {
	}

	/**
	 * The transitions defined for a state, by event.
	 * @param from the state
	 * @return the target state per event, empty for a terminal state
	 */
	public static Map<PublishEvent, PublishState> transitions(PublishState from) {
		return TRANSITIONS.getOrDefault(from, Map.of());
	}

	/**
	 * Whether an event is legal in a state.
	 * @param from the state
	 * @param event the event
	 * @return {@code true} if the event has a defined transition
	 */
	public static boolean allows(PublishState from, PublishEvent event) {
		return next(from, event) != null;
	}

	/**
	 * The state that an event leads to.
	 * @param from the state
	 * @param event the event
	 * @return the next state, or {@code null} if the event is illegal in this state
	 */
	public static @Nullable PublishState next(PublishState from, PublishEvent event) {
		return transitions(from).get(event);
	}

	/**
	 * The next step for a job in the given state.
	 * @param state the state
	 * @return the action the worker must take
	 */
	public static PublishAction action(PublishState state) {
		return switch (state) {
			case QUEUED, UPLOADING -> PublishAction.UPLOAD;
			case UPLOADED, VALIDATING -> PublishAction.POLL_VALIDATION;
			case VALIDATED -> PublishAction.PUBLISH_IF_AUTO;
			case PUBLISHING -> PublishAction.PUBLISH;
			case PUBLISHED, FAILED, SUPERSEDED -> PublishAction.NONE;
		};
	}

	/**
	 * The event that a state reported by the upstream implies.
	 * @param upstream the upstream deployment state
	 * @return the event, or {@code null} when the state carries no transition (for
	 * example {@code PENDING} or an unknown state)
	 */
	public static @Nullable PublishEvent eventFor(CentralDeploymentState upstream) {
		return switch (upstream) {
			case VALIDATING -> PublishEvent.VALIDATION_STARTED;
			case VALIDATED -> PublishEvent.VALIDATION_SUCCEEDED;
			case PUBLISHING -> PublishEvent.PUBLISH_STARTED;
			case PUBLISHED -> PublishEvent.PUBLISH_SUCCEEDED;
			case FAILED -> PublishEvent.FAILED;
			case PENDING, UNKNOWN -> null;
		};
	}

	/**
	 * Whether the state is final.
	 * @param state the state
	 * @return {@code true} for {@code PUBLISHED}, {@code FAILED} and {@code SUPERSEDED}
	 */
	public static boolean isTerminal(PublishState state) {
		return switch (state) {
			case PUBLISHED, FAILED, SUPERSEDED -> true;
			case QUEUED, UPLOADING, UPLOADED, VALIDATING, VALIDATED, PUBLISHING -> false;
		};
	}

	/**
	 * Whether a job in the state keeps its coordinate owners.
	 * @param state the state
	 * @return {@code true} if the state blocks another deployment of the same coordinate
	 */
	public static boolean occupiesGav(PublishState state) {
		return switch (state) {
			case QUEUED, UPLOADING, UPLOADED, VALIDATING, VALIDATED, PUBLISHING, PUBLISHED -> true;
			case FAILED, SUPERSEDED -> false;
		};
	}

	/**
	 * The acceptance rule for an owner in the given state.
	 * <p>
	 * A job that has started publishing cannot be superseded by a newer upload, even
	 * though the worker may mark itself {@code SUPERSEDED} when it detects that it lost
	 * ownership.
	 * @param state the owner's state
	 * @return what acceptance must do with the owner
	 */
	public static SupersedeOutcome supersedeOutcome(PublishState state) {
		return switch (state) {
			case QUEUED, UPLOADING, UPLOADED, VALIDATING, VALIDATED -> SupersedeOutcome.SUPERSEDE;
			case PUBLISHED -> SupersedeOutcome.ALREADY_PUBLISHED;
			case PUBLISHING -> SupersedeOutcome.IN_FLIGHT;
			case FAILED, SUPERSEDED -> SupersedeOutcome.NONE;
		};
	}

	/**
	 * The rule for a client request to publish a job in the given state.
	 * @param state the job's state
	 * @return what the request must do
	 */
	public static PublishRequestOutcome publishRequestOutcome(PublishState state) {
		return switch (state) {
			case VALIDATED -> PublishRequestOutcome.ACCEPTED;
			case PUBLISHING -> PublishRequestOutcome.IN_PROGRESS;
			case PUBLISHED -> PublishRequestOutcome.ALREADY_PUBLISHED;
			case QUEUED, UPLOADING, UPLOADED, VALIDATING, FAILED, SUPERSEDED -> PublishRequestOutcome.REJECTED;
		};
	}

	/**
	 * Whether a deployment in the state can still be deleted.
	 * @param state the state
	 * @return {@code false} once publishing has started
	 */
	public static boolean isDeletable(PublishState state) {
		return switch (state) {
			case PUBLISHED, PUBLISHING -> false;
			case QUEUED, UPLOADING, UPLOADED, VALIDATING, VALIDATED, FAILED, SUPERSEDED -> true;
		};
	}

	/**
	 * Apply an event to a job.
	 * @param job the job
	 * @param event the event
	 * @param now the update time, used only when the state changes
	 * @return the job in its new state; the same instance when the job is terminal or the
	 * transition is a self-transition
	 * @throws IllegalStateException if the event is not legal in the job's current state
	 */
	public static PublishJob apply(PublishJob job, PublishEvent event, Instant now) {
		if (isTerminal(job.state())) {
			return job;
		}
		PublishState to = next(job.state(), event);
		if (to == null) {
			throw new IllegalStateException(
					"Cannot apply %s to a publish job in state %s".formatted(event, job.state()));
		}
		return to == job.state() ? job : job.transition(to, now);
	}

	private static Map<PublishState, Map<PublishEvent, PublishState>> transitions() {
		Map<PublishState, Map<PublishEvent, PublishState>> transitions = new EnumMap<>(PublishState.class);
		transitions.put(PublishState.QUEUED,
				Map.of(PublishEvent.UPLOAD_STARTED, PublishState.UPLOADING, PublishEvent.UPLOAD_RETRY_REQUESTED,
						PublishState.QUEUED, PublishEvent.FAILED, PublishState.FAILED, PublishEvent.SUPERSEDED,
						PublishState.SUPERSEDED, PublishEvent.DELETED, PublishState.FAILED));
		transitions.put(PublishState.UPLOADING,
				Map.of(PublishEvent.UPLOAD_STARTED, PublishState.UPLOADING, PublishEvent.UPLOAD_SUCCEEDED,
						PublishState.UPLOADED, PublishEvent.UPLOAD_RETRY_REQUESTED, PublishState.QUEUED,
						PublishEvent.FAILED, PublishState.FAILED, PublishEvent.SUPERSEDED, PublishState.SUPERSEDED,
						PublishEvent.DELETED, PublishState.FAILED));
		transitions.put(PublishState.UPLOADED,
				Map.of(PublishEvent.UPLOAD_RETRY_REQUESTED, PublishState.QUEUED, PublishEvent.VALIDATION_STARTED,
						PublishState.VALIDATING, PublishEvent.VALIDATION_SUCCEEDED, PublishState.VALIDATED,
						PublishEvent.PUBLISH_STARTED, PublishState.PUBLISHING, PublishEvent.PUBLISH_SUCCEEDED,
						PublishState.PUBLISHED, PublishEvent.FAILED, PublishState.FAILED, PublishEvent.SUPERSEDED,
						PublishState.SUPERSEDED, PublishEvent.DELETED, PublishState.FAILED));
		transitions.put(PublishState.VALIDATING,
				Map.of(PublishEvent.VALIDATION_STARTED, PublishState.VALIDATING, PublishEvent.VALIDATION_SUCCEEDED,
						PublishState.VALIDATED, PublishEvent.PUBLISH_STARTED, PublishState.PUBLISHING,
						PublishEvent.PUBLISH_SUCCEEDED, PublishState.PUBLISHED, PublishEvent.FAILED,
						PublishState.FAILED, PublishEvent.SUPERSEDED, PublishState.SUPERSEDED, PublishEvent.DELETED,
						PublishState.FAILED));
		transitions.put(PublishState.VALIDATED,
				Map.of(PublishEvent.VALIDATION_SUCCEEDED, PublishState.VALIDATED, PublishEvent.PUBLISH_REQUESTED,
						PublishState.PUBLISHING, PublishEvent.PUBLISH_STARTED, PublishState.PUBLISHING,
						PublishEvent.PUBLISH_SUCCEEDED, PublishState.PUBLISHED, PublishEvent.FAILED,
						PublishState.FAILED, PublishEvent.SUPERSEDED, PublishState.SUPERSEDED, PublishEvent.DELETED,
						PublishState.FAILED));
		transitions.put(PublishState.PUBLISHING,
				Map.of(PublishEvent.PUBLISH_STARTED, PublishState.PUBLISHING, PublishEvent.PUBLISH_SUCCEEDED,
						PublishState.PUBLISHED, PublishEvent.FAILED, PublishState.FAILED, PublishEvent.SUPERSEDED,
						PublishState.SUPERSEDED));
		transitions.put(PublishState.PUBLISHED, Map.of());
		transitions.put(PublishState.FAILED, Map.of());
		transitions.put(PublishState.SUPERSEDED, Map.of());
		return Map.copyOf(transitions);
	}

	/** What acceptance must do with the owner of a coordinate. */
	public enum SupersedeOutcome {

		/** The owner can be superseded by the newer bundle. */
		SUPERSEDE,

		/** The coordinate is published and cannot be overwritten. */
		ALREADY_PUBLISHED,

		/** The owner has started publishing; the newer upload must be rejected. */
		IN_FLIGHT,

		/** The owner no longer occupies the coordinate. */
		NONE

	}

	/** What a client request to publish an existing job must do. */
	public enum PublishRequestOutcome {

		/** The job is validated and may start publishing. */
		ACCEPTED,

		/** The job is already publishing; the request is a no-op retry. */
		IN_PROGRESS,

		/** The job is already published; the request is a no-op success. */
		ALREADY_PUBLISHED,

		/** The job is not in a state that can be published. */
		REJECTED

	}

}
