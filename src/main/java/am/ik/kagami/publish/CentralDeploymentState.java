package am.ik.kagami.publish;

import com.fasterxml.jackson.annotation.JsonCreator;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * The deployment state reported by the Sonatype Central Portal.
 * <p>
 * Unknown or missing values are mapped to {@link #UNKNOWN} instead of failing the
 * response, because the upstream may add states and the worker treats an unknown state as
 * "poll again later".
 */
public enum CentralDeploymentState {

	/** Accepted upstream but not validating yet. */
	PENDING,

	/** Validation is running. */
	VALIDATING,

	/** Validation finished successfully. */
	VALIDATED,

	/** Publishing has started upstream. */
	PUBLISHING,

	/** The deployment is published. */
	PUBLISHED,

	/** The deployment failed upstream. */
	FAILED,

	/** A state this client does not know. */
	UNKNOWN;

	/**
	 * Parse the upstream string, falling back to {@link #UNKNOWN}.
	 * @param value the value reported by the upstream, may be {@code null}
	 * @return the matching state, or {@link #UNKNOWN}
	 */
	@JsonCreator
	public static CentralDeploymentState from(@Nullable String value) {
		if (value == null || value.isBlank()) {
			return UNKNOWN;
		}
		try {
			return valueOf(value.trim().toUpperCase(Locale.ROOT));
		}
		catch (IllegalArgumentException e) {
			return UNKNOWN;
		}
	}

}
