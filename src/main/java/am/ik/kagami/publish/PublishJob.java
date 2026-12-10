package am.ik.kagami.publish;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * A durable publish job created from an accepted bundle.
 *
 * @param id the synthetic job id returned to the client
 * @param sequence the monotonic acceptance order, used as the fencing token
 * @param state the lifecycle state
 * @param bundleSha256 the SHA-256 of the accepted bundle, the idempotency key
 * @param gavs the coordinates contained in the bundle
 * @param targetId the upstream target the job is sent to
 * @param name the deployment name sent to the upstream
 * @param publishingType the upstream publishing type, {@code AUTOMATIC} or
 * {@code USER_MANAGED}
 * @param centralDeploymentId the upstream deployment id, set after the upload
 * @param attempts the number of upstream attempts made for a retryable error
 * @param lastError the latest error, if any
 * @param createdAt when the job was accepted
 * @param updatedAt when the job was last updated
 */
public record PublishJob(String id, long sequence, PublishState state, String bundleSha256, Set<Gav> gavs,
		String targetId, String name, String publishingType, @Nullable String centralDeploymentId, int attempts,
		@Nullable String lastError, Instant createdAt, Instant updatedAt) {

	public PublishJob {
		Objects.requireNonNull(id, "id is required");
		Objects.requireNonNull(state, "state is required");
		Objects.requireNonNull(bundleSha256, "bundleSha256 is required");
		gavs = Set.copyOf(gavs);
		Objects.requireNonNull(targetId, "targetId is required");
		Objects.requireNonNull(name, "name is required");
		Objects.requireNonNull(publishingType, "publishingType is required");
		Objects.requireNonNull(createdAt, "createdAt is required");
		Objects.requireNonNull(updatedAt, "updatedAt is required");
	}

	/**
	 * A copy of this job with a new state.
	 * @param newState the new state
	 * @param now the update time
	 * @return the updated job
	 */
	public PublishJob transition(PublishState newState, Instant now) {
		return toBuilder().state(newState).updatedAt(now).build();
	}

	/**
	 * A copy of this job that records the upstream deployment id.
	 * @param deploymentId the upstream deployment id
	 * @param now the update time
	 * @return the updated job
	 */
	public PublishJob withDeploymentId(String deploymentId, Instant now) {
		return toBuilder().centralDeploymentId(deploymentId).updatedAt(now).build();
	}

	/**
	 * A copy of this job with an updated attempt count and error.
	 * @param newAttempts the attempt count
	 * @param error the latest error, or {@code null} to clear it
	 * @param now the update time
	 * @return the updated job
	 */
	public PublishJob withAttempt(int newAttempts, @Nullable String error, Instant now) {
		return toBuilder().attempts(newAttempts).lastError(error).updatedAt(now).build();
	}

	/**
	 * A copy of this job with an error message.
	 * @param error the error
	 * @param now the update time
	 * @return the updated job
	 */
	public PublishJob withError(String error, Instant now) {
		return toBuilder().lastError(error).updatedAt(now).build();
	}

	public static Builder builder() {
		return new Builder();
	}

	public Builder toBuilder() {
		return new Builder().id(this.id)
			.sequence(this.sequence)
			.state(this.state)
			.bundleSha256(this.bundleSha256)
			.gavs(this.gavs)
			.targetId(this.targetId)
			.name(this.name)
			.publishingType(this.publishingType)
			.centralDeploymentId(this.centralDeploymentId)
			.attempts(this.attempts)
			.lastError(this.lastError)
			.createdAt(this.createdAt)
			.updatedAt(this.updatedAt);
	}

	public static final class Builder {

		@Nullable private String id;

		private long sequence;

		@Nullable private PublishState state;

		@Nullable private String bundleSha256;

		private Set<Gav> gavs = Set.of();

		@Nullable private String targetId;

		@Nullable private String name;

		@Nullable private String publishingType;

		@Nullable private String centralDeploymentId;

		private int attempts;

		@Nullable private String lastError;

		@Nullable private Instant createdAt;

		@Nullable private Instant updatedAt;

		private Builder() {
		}

		public Builder id(String id) {
			this.id = id;
			return this;
		}

		public Builder sequence(long sequence) {
			this.sequence = sequence;
			return this;
		}

		public Builder state(PublishState state) {
			this.state = state;
			return this;
		}

		public Builder bundleSha256(String bundleSha256) {
			this.bundleSha256 = bundleSha256;
			return this;
		}

		public Builder gavs(Set<Gav> gavs) {
			this.gavs = gavs;
			return this;
		}

		public Builder targetId(String targetId) {
			this.targetId = targetId;
			return this;
		}

		public Builder name(String name) {
			this.name = name;
			return this;
		}

		public Builder publishingType(String publishingType) {
			this.publishingType = publishingType;
			return this;
		}

		public Builder centralDeploymentId(@Nullable String centralDeploymentId) {
			this.centralDeploymentId = centralDeploymentId;
			return this;
		}

		public Builder attempts(int attempts) {
			this.attempts = attempts;
			return this;
		}

		public Builder lastError(@Nullable String lastError) {
			this.lastError = lastError;
			return this;
		}

		public Builder createdAt(Instant createdAt) {
			this.createdAt = createdAt;
			return this;
		}

		public Builder updatedAt(Instant updatedAt) {
			this.updatedAt = updatedAt;
			return this;
		}

		public PublishJob build() {
			return new PublishJob(Objects.requireNonNull(this.id, "id is required"), this.sequence,
					Objects.requireNonNull(this.state, "state is required"),
					Objects.requireNonNull(this.bundleSha256, "bundleSha256 is required"), this.gavs,
					Objects.requireNonNull(this.targetId, "targetId is required"),
					Objects.requireNonNull(this.name, "name is required"),
					Objects.requireNonNull(this.publishingType, "publishingType is required"), this.centralDeploymentId,
					this.attempts, this.lastError, Objects.requireNonNull(this.createdAt, "createdAt is required"),
					Objects.requireNonNull(this.updatedAt, "updatedAt is required"));
		}

	}

}
