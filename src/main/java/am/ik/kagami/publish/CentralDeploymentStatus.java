package am.ik.kagami.publish;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * The deployment status reported by the Sonatype Central Portal.
 * <p>
 * Unknown properties are ignored because the upstream may add fields. Missing fields are
 * normalized so that callers never have to check for {@code null} collections.
 *
 * @param deploymentId the upstream deployment id
 * @param deploymentName the deployment name
 * @param deploymentState the upstream state
 * @param purls the published package URLs
 * @param errors the validation errors by category
 * @param warnings the validation warnings
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CentralDeploymentStatus(@Nullable String deploymentId, @Nullable String deploymentName,
		@Nullable CentralDeploymentState deploymentState, @Nullable List<String> purls,
		@Nullable Map<String, List<String>> errors, @Nullable List<String> warnings) {

	public CentralDeploymentStatus {
		deploymentState = deploymentState == null ? CentralDeploymentState.UNKNOWN : deploymentState;
		purls = purls == null ? List.of() : List.copyOf(purls);
		errors = errors == null ? Map.of() : Map.copyOf(errors);
		warnings = warnings == null ? List.of() : List.copyOf(warnings);
	}

	/**
	 * The normalized upstream state, never {@code null}.
	 * @return the upstream state, or {@link CentralDeploymentState#UNKNOWN}
	 */
	public CentralDeploymentState state() {
		return this.deploymentState == null ? CentralDeploymentState.UNKNOWN : this.deploymentState;
	}

	/**
	 * The validation errors, never {@code null}.
	 * @return the errors by category
	 */
	public Map<String, List<String>> errorMap() {
		return this.errors == null ? Map.of() : this.errors;
	}

	public static Builder builder() {
		return new Builder();
	}

	public static final class Builder {

		@Nullable private String deploymentId;

		@Nullable private String deploymentName;

		private CentralDeploymentState deploymentState = CentralDeploymentState.UNKNOWN;

		private List<String> purls = List.of();

		private Map<String, List<String>> errors = Map.of();

		private List<String> warnings = List.of();

		private Builder() {
		}

		public Builder deploymentId(@Nullable String deploymentId) {
			this.deploymentId = deploymentId;
			return this;
		}

		public Builder deploymentName(@Nullable String deploymentName) {
			this.deploymentName = deploymentName;
			return this;
		}

		public Builder deploymentState(CentralDeploymentState deploymentState) {
			this.deploymentState = deploymentState;
			return this;
		}

		public Builder purls(List<String> purls) {
			this.purls = purls;
			return this;
		}

		public Builder errors(Map<String, List<String>> errors) {
			this.errors = errors;
			return this;
		}

		public Builder warnings(List<String> warnings) {
			this.warnings = warnings;
			return this;
		}

		public CentralDeploymentStatus build() {
			return new CentralDeploymentStatus(this.deploymentId, this.deploymentName, this.deploymentState, this.purls,
					this.errors, this.warnings);
		}

	}

}
