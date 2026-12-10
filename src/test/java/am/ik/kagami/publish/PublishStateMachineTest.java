package am.ik.kagami.publish;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class PublishStateMachineTest {

	private static final Instant CREATED = Instant.parse("2026-01-01T00:00:00Z");

	private static final Instant LATER = CREATED.plusSeconds(60);

	@ParameterizedTest
	@MethodSource("expectedTransitions")
	void declaresEveryLegalTransition(PublishState from, Map<PublishEvent, PublishState> expected) {
		assertThat(PublishStateMachine.transitions(from)).containsExactlyInAnyOrderEntriesOf(expected);
		for (PublishEvent event : PublishEvent.values()) {
			assertThat(PublishStateMachine.allows(from, event)).as("%s in %s", event, from)
				.isEqualTo(expected.containsKey(event));
		}
	}

	static Stream<Arguments> expectedTransitions() {
		return Stream.of(
				arguments(PublishState.QUEUED,
						Map.of(PublishEvent.UPLOAD_STARTED, PublishState.UPLOADING, PublishEvent.UPLOAD_RETRY_REQUESTED,
								PublishState.QUEUED, PublishEvent.FAILED, PublishState.FAILED, PublishEvent.SUPERSEDED,
								PublishState.SUPERSEDED, PublishEvent.DELETED, PublishState.FAILED)),
				arguments(PublishState.UPLOADING,
						Map.of(PublishEvent.UPLOAD_STARTED, PublishState.UPLOADING, PublishEvent.UPLOAD_SUCCEEDED,
								PublishState.UPLOADED, PublishEvent.UPLOAD_RETRY_REQUESTED, PublishState.QUEUED,
								PublishEvent.FAILED, PublishState.FAILED, PublishEvent.SUPERSEDED,
								PublishState.SUPERSEDED, PublishEvent.DELETED, PublishState.FAILED)),
				arguments(PublishState.UPLOADED,
						Map.of(PublishEvent.UPLOAD_RETRY_REQUESTED, PublishState.QUEUED,
								PublishEvent.VALIDATION_STARTED, PublishState.VALIDATING,
								PublishEvent.VALIDATION_SUCCEEDED, PublishState.VALIDATED, PublishEvent.PUBLISH_STARTED,
								PublishState.PUBLISHING, PublishEvent.PUBLISH_SUCCEEDED, PublishState.PUBLISHED,
								PublishEvent.FAILED, PublishState.FAILED, PublishEvent.SUPERSEDED,
								PublishState.SUPERSEDED, PublishEvent.DELETED, PublishState.FAILED)),
				arguments(PublishState.VALIDATING,
						Map.of(PublishEvent.VALIDATION_STARTED, PublishState.VALIDATING,
								PublishEvent.VALIDATION_SUCCEEDED, PublishState.VALIDATED, PublishEvent.PUBLISH_STARTED,
								PublishState.PUBLISHING, PublishEvent.PUBLISH_SUCCEEDED, PublishState.PUBLISHED,
								PublishEvent.FAILED, PublishState.FAILED, PublishEvent.SUPERSEDED,
								PublishState.SUPERSEDED, PublishEvent.DELETED, PublishState.FAILED)),
				arguments(PublishState.VALIDATED,
						Map.of(PublishEvent.VALIDATION_SUCCEEDED, PublishState.VALIDATED,
								PublishEvent.PUBLISH_REQUESTED, PublishState.PUBLISHING, PublishEvent.PUBLISH_STARTED,
								PublishState.PUBLISHING, PublishEvent.PUBLISH_SUCCEEDED, PublishState.PUBLISHED,
								PublishEvent.FAILED, PublishState.FAILED, PublishEvent.SUPERSEDED,
								PublishState.SUPERSEDED, PublishEvent.DELETED, PublishState.FAILED)),
				arguments(PublishState.PUBLISHING,
						Map.of(PublishEvent.PUBLISH_STARTED, PublishState.PUBLISHING, PublishEvent.PUBLISH_SUCCEEDED,
								PublishState.PUBLISHED, PublishEvent.FAILED, PublishState.FAILED,
								PublishEvent.SUPERSEDED, PublishState.SUPERSEDED)),
				arguments(PublishState.PUBLISHED, Map.of()), arguments(PublishState.FAILED, Map.of()),
				arguments(PublishState.SUPERSEDED, Map.of()));
	}

	@ParameterizedTest
	@MethodSource("expectedStateFacts")
	void declaresTheStateFacts(PublishState state, PublishAction action, boolean terminal, boolean occupiesGav,
			PublishStateMachine.SupersedeOutcome supersede, PublishStateMachine.PublishRequestOutcome publishRequest,
			boolean deletable) {
		assertThat(PublishStateMachine.action(state)).isEqualTo(action);
		assertThat(PublishStateMachine.isTerminal(state)).isEqualTo(terminal);
		assertThat(PublishStateMachine.occupiesGav(state)).isEqualTo(occupiesGav);
		assertThat(PublishStateMachine.supersedeOutcome(state)).isEqualTo(supersede);
		assertThat(PublishStateMachine.publishRequestOutcome(state)).isEqualTo(publishRequest);
		assertThat(PublishStateMachine.isDeletable(state)).isEqualTo(deletable);
	}

	static Stream<Arguments> expectedStateFacts() {
		return Stream.of(
				arguments(PublishState.QUEUED, PublishAction.UPLOAD, false, true,
						PublishStateMachine.SupersedeOutcome.SUPERSEDE,
						PublishStateMachine.PublishRequestOutcome.REJECTED, true),
				arguments(PublishState.UPLOADING, PublishAction.UPLOAD, false, true,
						PublishStateMachine.SupersedeOutcome.SUPERSEDE,
						PublishStateMachine.PublishRequestOutcome.REJECTED, true),
				arguments(PublishState.UPLOADED, PublishAction.POLL_VALIDATION, false, true,
						PublishStateMachine.SupersedeOutcome.SUPERSEDE,
						PublishStateMachine.PublishRequestOutcome.REJECTED, true),
				arguments(PublishState.VALIDATING, PublishAction.POLL_VALIDATION, false, true,
						PublishStateMachine.SupersedeOutcome.SUPERSEDE,
						PublishStateMachine.PublishRequestOutcome.REJECTED, true),
				arguments(PublishState.VALIDATED, PublishAction.PUBLISH_IF_AUTO, false, true,
						PublishStateMachine.SupersedeOutcome.SUPERSEDE,
						PublishStateMachine.PublishRequestOutcome.ACCEPTED, true),
				arguments(PublishState.PUBLISHING, PublishAction.PUBLISH, false, true,
						PublishStateMachine.SupersedeOutcome.IN_FLIGHT,
						PublishStateMachine.PublishRequestOutcome.IN_PROGRESS, false),
				arguments(PublishState.PUBLISHED, PublishAction.NONE, true, true,
						PublishStateMachine.SupersedeOutcome.ALREADY_PUBLISHED,
						PublishStateMachine.PublishRequestOutcome.ALREADY_PUBLISHED, false),
				arguments(PublishState.FAILED, PublishAction.NONE, true, false,
						PublishStateMachine.SupersedeOutcome.NONE, PublishStateMachine.PublishRequestOutcome.REJECTED,
						true),
				arguments(PublishState.SUPERSEDED, PublishAction.NONE, true, false,
						PublishStateMachine.SupersedeOutcome.NONE, PublishStateMachine.PublishRequestOutcome.REJECTED,
						true));
	}

	@ParameterizedTest
	@MethodSource("expectedEvents")
	void mapsAnUpstreamStateToAnEvent(CentralDeploymentState upstream, @Nullable PublishEvent expected) {
		assertThat(PublishStateMachine.eventFor(upstream)).isEqualTo(expected);
	}

	static Stream<Arguments> expectedEvents() {
		return Stream.of(arguments(CentralDeploymentState.PENDING, null),
				arguments(CentralDeploymentState.VALIDATING, PublishEvent.VALIDATION_STARTED),
				arguments(CentralDeploymentState.VALIDATED, PublishEvent.VALIDATION_SUCCEEDED),
				arguments(CentralDeploymentState.PUBLISHING, PublishEvent.PUBLISH_STARTED),
				arguments(CentralDeploymentState.PUBLISHED, PublishEvent.PUBLISH_SUCCEEDED),
				arguments(CentralDeploymentState.FAILED, PublishEvent.FAILED),
				arguments(CentralDeploymentState.UNKNOWN, null));
	}

	@Test
	void parsesAnUpstreamStateString() {
		assertThat(CentralDeploymentState.from("PUBLISHED")).isEqualTo(CentralDeploymentState.PUBLISHED);
		assertThat(CentralDeploymentState.from(" published ")).isEqualTo(CentralDeploymentState.PUBLISHED);
		assertThat(CentralDeploymentState.from(null)).isEqualTo(CentralDeploymentState.UNKNOWN);
		assertThat(CentralDeploymentState.from("SOMETHING_NEW")).isEqualTo(CentralDeploymentState.UNKNOWN);
	}

	@Test
	void followsTheHappyPath() {
		PublishJob job = job(PublishState.QUEUED);
		job = assertTransition(job, PublishEvent.UPLOAD_STARTED, PublishState.UPLOADING);
		job = assertTransition(job, PublishEvent.UPLOAD_SUCCEEDED, PublishState.UPLOADED);
		job = assertTransition(job, PublishEvent.VALIDATION_STARTED, PublishState.VALIDATING);
		job = assertTransition(job, PublishEvent.VALIDATION_SUCCEEDED, PublishState.VALIDATED);
		job = assertTransition(job, PublishEvent.PUBLISH_STARTED, PublishState.PUBLISHING);
		assertTransition(job, PublishEvent.PUBLISH_SUCCEEDED, PublishState.PUBLISHED);
	}

	private static PublishJob assertTransition(PublishJob job, PublishEvent event, PublishState expected) {
		PublishJob next = PublishStateMachine.apply(job, event, LATER);
		assertThat(next.state()).isEqualTo(expected);
		assertThat(next.updatedAt()).isEqualTo(LATER);
		return next;
	}

	@Test
	void keepsTheJobUnchangedForASelfTransition() {
		PublishJob validating = job(PublishState.VALIDATING);

		assertThat(PublishStateMachine.apply(validating, PublishEvent.VALIDATION_STARTED, LATER)).isSameAs(validating);
	}

	@Test
	void keepsATerminalJobUnchanged() {
		PublishJob published = job(PublishState.PUBLISHED);

		assertThat(PublishStateMachine.apply(published, PublishEvent.PUBLISH_SUCCEEDED, LATER)).isSameAs(published);
		assertThat(PublishStateMachine.apply(published, PublishEvent.FAILED, LATER)).isSameAs(published);
	}

	@Test
	void rejectsAnEventThatIsIllegalInTheCurrentState() {
		PublishJob queued = job(PublishState.QUEUED);

		assertThatThrownBy(() -> PublishStateMachine.apply(queued, PublishEvent.PUBLISH_REQUESTED, LATER))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("PUBLISH_REQUESTED")
			.hasMessageContaining("QUEUED");
	}

	private static PublishJob job(PublishState state) {
		return PublishJob.builder()
			.id("job")
			.sequence(1)
			.state(state)
			.bundleSha256("sha256")
			.gavs(Set.of(new Gav("com.example", "demo", "1.0.0")))
			.targetId("central")
			.name("Deployment")
			.publishingType("AUTOMATIC")
			.createdAt(CREATED)
			.updatedAt(CREATED)
			.build();
	}

}
