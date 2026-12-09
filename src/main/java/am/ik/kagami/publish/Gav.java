package am.ik.kagami.publish;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * A Maven coordinate: group ID, artifact ID and version.
 * <p>
 * The version is part of the identity. A deployment of a different version is a different
 * coordinate and is never superseded by it.
 *
 * @param groupId the group ID
 * @param artifactId the artifact ID
 * @param version the version
 */
public record Gav(String groupId, String artifactId, String version) implements Comparable<Gav> {

	public Gav {
		Objects.requireNonNull(groupId, "groupId is required");
		Objects.requireNonNull(artifactId, "artifactId is required");
		Objects.requireNonNull(version, "version is required");
		if (groupId.isEmpty() || artifactId.isEmpty() || version.isEmpty()) {
			throw new IllegalArgumentException("GAV components must not be empty");
		}
	}

	/**
	 * Whether the group ID is equal to or below the given namespace.
	 * @param namespace a group ID prefix
	 * @return {@code true} if the group ID is the namespace or starts with
	 * {@code namespace + "."}
	 */
	public boolean isWithin(String namespace) {
		return this.groupId.equals(namespace) || this.groupId.startsWith(namespace + ".");
	}

	/**
	 * The coordinate in {@code groupId:artifactId:version} form.
	 * @return the coordinate
	 */
	public String coordinates() {
		return this.groupId + ":" + this.artifactId + ":" + this.version;
	}

	/**
	 * The package URL of this coordinate.
	 * @return the purl
	 */
	public String purl() {
		return "pkg:maven/%s/%s@%s".formatted(this.groupId, this.artifactId, this.version);
	}

	@Override
	public int compareTo(Gav other) {
		int result = this.groupId.compareTo(other.groupId);
		if (result != 0) {
			return result;
		}
		result = this.artifactId.compareTo(other.artifactId);
		return result != 0 ? result : this.version.compareTo(other.version);
	}

	public static Builder builder() {
		return new Builder();
	}

	public static final class Builder {

		@Nullable private String groupId;

		@Nullable private String artifactId;

		@Nullable private String version;

		private Builder() {
		}

		public Builder groupId(String groupId) {
			this.groupId = groupId;
			return this;
		}

		public Builder artifactId(String artifactId) {
			this.artifactId = artifactId;
			return this;
		}

		public Builder version(String version) {
			this.version = version;
			return this;
		}

		public Gav build() {
			return new Gav(Objects.requireNonNull(this.groupId, "groupId is required"),
					Objects.requireNonNull(this.artifactId, "artifactId is required"),
					Objects.requireNonNull(this.version, "version is required"));
		}

	}

}
